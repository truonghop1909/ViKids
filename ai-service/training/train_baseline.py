"""Script offline huấn luyện & đối chứng Baseline TF-IDF + LogReg / Linear SVM.

Script thuộc tầng training/ (tuyệt đối KHÔNG import vào app/ runtime).
Các hàm thuần (đọc JSONL, chống leakage, tính metric, confusion matrix, quét ngưỡng)
chỉ dùng Python stdlib để chạy kiểm thử trên CI nhẹ; thư viện `scikit-learn`/`joblib`
được nạp lười khi chạy bước huấn luyện thực tế.

Tuân thủ:
- RULE-M01: Chống Data Leakage cứng (giao text_hash train/val/test == 0, CHỈ fit
  FeatureUnion + Classifier trên train.jsonl, CHỈ quét ngưỡng & chọn mô hình trên val.jsonl).
- RULE-M02: Ánh xạ nhãn rõ ràng CLEAN -> 0, TOXIC -> 1; đối chứng công bằng trên cùng test.jsonl.
- RULE-M03: Báo cáo đầy đủ chỉ số theo 8 nhóm lỗi slice_tags tiếng Việt.
- RULE-M04: Xuất toàn bộ artifact vào ai-service/artifacts/baseline/ (đã nằm trong .gitignore).
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import json
import math
from pathlib import Path
import random
import shutil
import sys
import time
from typing import Any

# Bảo đảm chạy trực tiếp bằng `python training/train_baseline.py` tìm được `app/` và `training/`
AI_SERVICE_ROOT = Path(__file__).resolve().parents[1]
if str(AI_SERVICE_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_SERVICE_ROOT))

from app.pipelines.text.normalizer import (  # noqa: E402
    NORMALIZER_VERSION,
    normalize_text,
)
from training.preprocess_dataset import (  # noqa: E402
    ID_TO_LABEL,
    LABEL_TO_ID,
    REQUIRED_EVAL_SLICES,
)

DEFAULT_DATA_DIR = AI_SERVICE_ROOT / "data" / "processed"
DEFAULT_OUTPUT_DIR = AI_SERVICE_ROOT / "artifacts" / "baseline"
DEFAULT_SEED = 42
DEFAULT_MIN_DF = 2
DEFAULT_MAX_FEATURES_WORD = 100_000
DEFAULT_MAX_FEATURES_CHAR = 100_000
DEFAULT_CV_FOLDS = 5
DEFAULT_LATENCY_SAMPLES = 200
DEFAULT_THRESHOLD = 0.50
DEFAULT_THRESHOLD_MIN = 0.10
DEFAULT_THRESHOLD_MAX = 0.90
DEFAULT_THRESHOLD_STEP = 0.01

MODEL_REGISTRY: dict[str, dict[str, str]] = {
    "tfidf_logreg": {
        "cli_alias": "logreg",
        "model_version": "baseline-tfidf-logreg-v1",
        "algorithm": (
            "FeatureUnion(word_tfidf 1-2 + char_wb_tfidf 3-5) "
            "+ LogisticRegression(class_weight='balanced')"
        ),
    },
    "tfidf_linear_svm": {
        "cli_alias": "svm",
        "model_version": "baseline-tfidf-linear-svm-v1",
        "algorithm": (
            "FeatureUnion(word_tfidf 1-2 + char_wb_tfidf 3-5) "
            "+ CalibratedClassifierCV(LinearSVC(class_weight='balanced'), method='sigmoid')"
        ),
    },
}

_SPLIT_NAMES: tuple[str, str, str] = ("train", "val", "test")
_WORD_TOKEN_PATTERN = r"(?u)(?:<[a-z]+>|\b\w+\b)"


@dataclass(frozen=True)
class ProcessedRecord:
    """Bản ghi đã chuẩn hóa nạp từ train/val/test.jsonl."""

    sample_id: str
    raw_text: str
    normalized_text: str
    label_id: int
    label: str
    original_label: str
    source: str
    slice_tags: list[str]
    text_hash: str


def _compute_file_sha256(file_path: Path) -> str:
    hasher = hashlib.sha256()
    with file_path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def _resolve_binary_label(row: dict[str, Any]) -> tuple[int, str]:
    """Đọc nhãn nhị phân fail-closed theo mapping CLEAN -> 0, TOXIC -> 1 (RULE-M02)."""
    raw_id = row.get("label_id")
    raw_label = row.get("label")

    parsed_id: int | None = None
    if raw_id is not None and str(raw_id).strip() != "":
        val = int(raw_id)
        if val not in ID_TO_LABEL:
            raise ValueError(f"label_id không hợp lệ (chỉ nhận 0 hoặc 1): {raw_id}")
        parsed_id = val

    parsed_label: str | None = None
    if raw_label is not None and str(raw_label).strip() != "":
        upper = str(raw_label).strip().upper()
        if upper not in LABEL_TO_ID:
            raise ValueError(f"label không hợp lệ (chỉ nhận CLEAN hoặc TOXIC): {raw_label}")
        parsed_label = upper

    if parsed_id is None and parsed_label is None:
        raise ValueError("Bản ghi thiếu cả label_id và label.")
    if parsed_id is not None and parsed_label is not None:
        if ID_TO_LABEL[parsed_id] != parsed_label:
            raise ValueError(
                f"Xung đột label_id={parsed_id} và label={parsed_label} trên cùng bản ghi."
            )
    if parsed_id is None:
        assert parsed_label is not None
        parsed_id = LABEL_TO_ID[parsed_label]
    if parsed_label is None:
        parsed_label = ID_TO_LABEL[parsed_id]

    return parsed_id, parsed_label


def load_processed_split(split_path: Path) -> list[ProcessedRecord]:
    """Đọc một tập JSONL đã chia; tái chuẩn hóa bằng normalizer.py nếu thiếu normalized_text."""
    if not split_path.is_file():
        raise FileNotFoundError(f"Không tìm thấy tệp dữ liệu split tại: {split_path}")

    records: list[ProcessedRecord] = []
    with split_path.open("r", encoding="utf-8-sig") as fh:
        for line_no, line in enumerate(fh, start=1):
            stripped = line.strip()
            if not stripped:
                continue
            row = json.loads(stripped)
            if not isinstance(row, dict):
                raise ValueError(f"Dòng {line_no} trong {split_path.name} không phải JSON object.")

            raw_text = str(row.get("raw_text") or row.get("text") or "").strip()
            raw_norm = row.get("normalized_text")
            if isinstance(raw_norm, str) and raw_norm.strip():
                normalized_text = raw_norm.strip()
            elif raw_text:
                # Chống lệch Training–Serving khi JSONL đầu vào thiếu normalized_text
                normalized_text = normalize_text(raw_text).normalized_text
            else:
                raise ValueError(
                    f"Dòng {line_no} trong {split_path.name} thiếu cả normalized_text và raw_text."
                )

            if not normalized_text:
                raise ValueError(
                    f"Dòng {line_no} trong {split_path.name} rỗng sau chuẩn hóa văn bản."
                )

            computed_hash = hashlib.sha256(normalized_text.encode("utf-8")).hexdigest()
            provided_hash = str(row.get("text_hash") or "").strip()
            text_hash = provided_hash if provided_hash else computed_hash
            # Fallback về normalized_text khi bản ghi JSONL chỉ cung cấp normalized_text
            if not raw_text:
                raw_text = normalized_text

            label_id, label = _resolve_binary_label(row)
            original_label = str(row.get("original_label") or label).strip().upper()
            source = str(row.get("source") or "unknown").strip()
            sample_id = str(row.get("sample_id") or f"{split_path.stem}_{line_no}").strip()
            raw_tags = row.get("slice_tags")
            slice_tags = (
                sorted({str(t).strip() for t in raw_tags if str(t).strip()})
                if isinstance(raw_tags, list)
                else []
            )

            records.append(
                ProcessedRecord(
                    sample_id=sample_id,
                    raw_text=raw_text,
                    normalized_text=normalized_text,
                    label_id=label_id,
                    label=label,
                    original_label=original_label,
                    source=source,
                    slice_tags=slice_tags,
                    text_hash=text_hash,
                )
            )

    if not records:
        raise ValueError(f"Tệp split rỗng: {split_path}")
    return records


def verify_split_anti_leakage(
    splits: dict[str, list[ProcessedRecord]],
) -> dict[str, Any]:
    """Kiểm định fail-closed chống Data Leakage trước khi fit (RULE-M01)."""
    hash_sets: dict[str, set[str]] = {}
    canonical_sets: dict[str, set[str]] = {}
    raw_sets: dict[str, set[str]] = {}

    for split_name in _SPLIT_NAMES:
        recs = splits.get(split_name, [])
        hash_sets[split_name] = {r.text_hash for r in recs}
        # Đối chiếu thêm SHA-256 từ normalized_text & raw_text.strip() chống lệch/giả mạo hash
        canonical_sets[split_name] = {
            hashlib.sha256(r.normalized_text.encode("utf-8")).hexdigest()
            for r in recs
        }
        raw_sets[split_name] = {r.raw_text.strip() for r in recs if r.raw_text.strip()}

    train_val_overlap = len(hash_sets["train"] & hash_sets["val"])
    train_test_overlap = len(hash_sets["train"] & hash_sets["test"])
    val_test_overlap = len(hash_sets["val"] & hash_sets["test"])

    canon_tv = len(canonical_sets["train"] & canonical_sets["val"])
    canon_tt = len(canonical_sets["train"] & canonical_sets["test"])
    canon_vt = len(canonical_sets["val"] & canonical_sets["test"])

    raw_tv = len(raw_sets["train"] & raw_sets["val"])
    raw_tt = len(raw_sets["train"] & raw_sets["test"])
    raw_vt = len(raw_sets["val"] & raw_sets["test"])

    audit: dict[str, Any] = {
        "train_val_overlap": train_val_overlap,
        "train_test_overlap": train_test_overlap,
        "val_test_overlap": val_test_overlap,
        "canonical_train_val_overlap": canon_tv,
        "canonical_train_test_overlap": canon_tt,
        "canonical_val_test_overlap": canon_vt,
        "raw_train_val_overlap": raw_tv,
        "raw_train_test_overlap": raw_tt,
        "raw_val_test_overlap": raw_vt,
        "passed": False,
    }

    violations = {k: v for k, v in audit.items() if isinstance(v, int) and v > 0}
    if violations:
        raise RuntimeError(
            f"Phát hiện Data Leakage giữa các tập train/val/test trước khi train (RULE-M01): "
            f"{violations}"
        )

    audit["passed"] = True
    return audit


def compute_confusion_matrix(
    y_true: list[int],
    y_pred: list[int],
) -> dict[str, int]:
    """Tính ma trận nhầm lẫn nhị phân {tn, fp, fn, tp} thuần stdlib."""
    if len(y_true) != len(y_pred):
        raise ValueError(
            f"Độ dài y_true ({len(y_true)}) và y_pred ({len(y_pred)}) không khớp."
        )

    tn = fp = fn = tp = 0
    for yt, yp in zip(y_true, y_pred):
        if yt == 1 and yp == 1:
            tp += 1
        elif yt == 0 and yp == 1:
            fp += 1
        elif yt == 1 and yp == 0:
            fn += 1
        else:
            tn += 1

    return {"tn": tn, "fp": fp, "fn": fn, "tp": tp}


def _safe_div(numerator: float, denominator: float) -> float:
    return numerator / denominator if denominator > 0 else 0.0


def compute_roc_auc(y_true: list[int], y_scores: list[float]) -> float | None:
    """Tính ROC-AUC chính xác (xử lý đầy đủ điểm hòa), trả None nếu chỉ có 1 lớp."""
    if len(y_true) != len(y_scores) or not y_true:
        return None
    total_pos = sum(1 for y in y_true if y == 1)
    total_neg = len(y_true) - total_pos
    if total_pos == 0 or total_neg == 0:
        return None

    paired = sorted(zip(y_scores, y_true), key=lambda item: item[0], reverse=True)
    tp = fp = 0
    prev_tp = prev_fp = 0
    area = 0.0

    idx = 0
    n = len(paired)
    while idx < n:
        score = paired[idx][0]
        group_pos = 0
        group_neg = 0
        while idx < n and paired[idx][0] == score:
            if paired[idx][1] == 1:
                group_pos += 1
            else:
                group_neg += 1
            idx += 1
        tp += group_pos
        fp += group_neg
        area += (fp - prev_fp) * (tp + prev_tp) / 2.0
        prev_tp, prev_fp = tp, fp

    return area / (total_pos * total_neg)


def compute_pr_auc(y_true: list[int], y_scores: list[float]) -> float | None:
    """Tính PR-AUC (Average Precision khớp scikit-learn), trả None nếu chỉ có 1 lớp."""
    if len(y_true) != len(y_scores) or not y_true:
        return None
    total_pos = sum(1 for y in y_true if y == 1)
    total_neg = len(y_true) - total_pos
    if total_pos == 0 or total_neg == 0:
        return None

    paired = sorted(zip(y_scores, y_true), key=lambda item: item[0], reverse=True)
    tp = fp = 0
    prev_recall = 0.0
    ap = 0.0

    idx = 0
    n = len(paired)
    while idx < n:
        score = paired[idx][0]
        group_pos = 0
        group_neg = 0
        while idx < n and paired[idx][0] == score:
            if paired[idx][1] == 1:
                group_pos += 1
            else:
                group_neg += 1
            idx += 1
        tp += group_pos
        fp += group_neg
        recall = tp / total_pos
        precision = tp / (tp + fp)
        ap += (recall - prev_recall) * precision
        prev_recall = recall

    return ap


def compute_classification_metrics(
    y_true: list[int],
    y_scores: list[float],
    threshold: float,
) -> dict[str, Any]:
    """Tính đầy đủ bộ chỉ số đánh giá nhị phân tại một ngưỡng quyết định."""
    if len(y_true) != len(y_scores):
        raise ValueError("Độ dài y_true và y_scores không khớp.")

    y_pred = [1 if score >= threshold else 0 for score in y_scores]
    cm = compute_confusion_matrix(y_true, y_pred)
    tn, fp, fn, tp = cm["tn"], cm["fp"], cm["fn"], cm["tp"]
    total = len(y_true)
    clean_support = tn + fp
    toxic_support = tp + fn

    # Trên slice đơn lớp (vd: quote_or_defense chỉ có CLEAN), trả None cho chỉ số không xác định
    # thay vì gán 0.0 làm kéo macro_f1 xuống 0.50 dù dự đoán đúng 100%.
    if toxic_support == 0:
        precision_toxic: float | None = 0.0 if (tp + fp) > 0 else None
        recall_toxic: float | None = None
        f1_toxic: float | None = None
        fnr: float | None = None
    else:
        precision_toxic = _safe_div(tp, tp + fp)
        recall_toxic = tp / toxic_support
        f1_toxic = _safe_div(
            2.0 * precision_toxic * recall_toxic,
            precision_toxic + recall_toxic,
        )
        fnr = fn / toxic_support

    if clean_support == 0:
        f1_clean: float | None = None
        fpr: float | None = None
    else:
        precision_clean = _safe_div(tn, tn + fn)
        recall_clean = tn / clean_support
        f1_clean = _safe_div(
            2.0 * precision_clean * recall_clean,
            precision_clean + recall_clean,
        )
        fpr = fp / clean_support

    macro_f1: float | None = (
        0.5 * (f1_clean + f1_toxic)
        if f1_clean is not None and f1_toxic is not None
        else None
    )
    accuracy: float | None = (tp + tn) / total if total > 0 else None

    roc_auc = compute_roc_auc(y_true, y_scores)
    pr_auc = compute_pr_auc(y_true, y_scores)

    return {
        "threshold": round(float(threshold), 4),
        "support": total,
        "clean_support": clean_support,
        "toxic_support": toxic_support,
        "precision": round(precision_toxic, 6) if precision_toxic is not None else None,
        "recall": round(recall_toxic, 6) if recall_toxic is not None else None,
        "f1_toxic": round(f1_toxic, 6) if f1_toxic is not None else None,
        "f1_clean": round(f1_clean, 6) if f1_clean is not None else None,
        "macro_f1": round(macro_f1, 6) if macro_f1 is not None else None,
        "accuracy": round(accuracy, 6) if accuracy is not None else None,
        "fpr": round(fpr, 6) if fpr is not None else None,
        "fnr": round(fnr, 6) if fnr is not None else None,
        "roc_auc": round(roc_auc, 6) if roc_auc is not None else None,
        "pr_auc": round(pr_auc, 6) if pr_auc is not None else None,
        "confusion_matrix": cm,
    }


def sweep_optimal_threshold(
    y_true: list[int],
    y_scores: list[float],
    *,
    metric: str = "macro_f1",
    min_threshold: float = DEFAULT_THRESHOLD_MIN,
    max_threshold: float = DEFAULT_THRESHOLD_MAX,
    step: float = DEFAULT_THRESHOLD_STEP,
) -> dict[str, Any]:
    """Quét lưới ngưỡng trên tập val ONLY để tối ưu Macro-F1 hoặc F1_TOXIC (RULE-M01)."""
    if metric not in ("macro_f1", "f1_toxic"):
        raise ValueError(f"metric quét ngưỡng không hợp lệ: {metric}")
    if step <= 0.0 or min_threshold <= 0.0 or max_threshold >= 1.0 or min_threshold > max_threshold:
        raise ValueError(
            f"Khoảng quét ngưỡng không hợp lệ: [{min_threshold}, {max_threshold}] step={step}"
        )
    if len(y_true) != len(y_scores) or not y_true:
        raise ValueError("y_true và y_scores phải không rỗng và có cùng độ dài khi quét ngưỡng.")
    val_pos = sum(1 for y in y_true if y == 1)
    val_neg = len(y_true) - val_pos
    if val_pos == 0 or val_neg == 0:
        raise ValueError(
            "Tập val phải chứa cả hai lớp CLEAN (0) và TOXIC (1) khi quét ngưỡng "
            f"(clean={val_neg}, toxic={val_pos})."
        )

    num_steps = int(round((max_threshold - min_threshold) / step))
    thresholds = [round(min_threshold + i * step, 4) for i in range(num_steps + 1)]
    thresholds = [t for t in thresholds if t <= round(max_threshold + 1e-9, 4)]

    best_threshold = DEFAULT_THRESHOLD
    best_metrics: dict[str, Any] | None = None
    best_rank: tuple[float, float, float, float] | None = None

    for candidate in thresholds:
        metrics = compute_classification_metrics(y_true, y_scores, candidate)
        primary = metrics[metric]
        secondary = metrics["f1_toxic"] if metric == "macro_f1" else metrics["macro_f1"]
        if primary is None:
            raise ValueError(
                f"Chỉ số '{metric}' không xác định (None) trên tập val tại ngưỡng {candidate}."
            )
        secondary_val = secondary if secondary is not None else 0.0
        # Tie-break tất định: ưu tiên điểm chính -> điểm phụ -> gần 0.50 hơn -> ngưỡng nhỏ hơn
        rank = (primary, secondary_val, -abs(candidate - 0.50), -candidate)
        if best_rank is None or rank > best_rank:
            best_rank = rank
            best_threshold = candidate
            best_metrics = metrics

    assert best_metrics is not None
    return {
        "metric": metric,
        "grid": {
            "min": min_threshold,
            "max": max_threshold,
            "step": step,
            "num_candidates": len(thresholds),
        },
        "best_threshold": best_threshold,
        "best_score": best_metrics[metric],
        "best_metrics": best_metrics,
    }


def compute_slice_metrics(
    records: list[ProcessedRecord],
    y_scores: list[float],
    threshold: float,
) -> dict[str, dict[str, Any]]:
    """Đánh giá hiệu năng theo từng slice_tag tiếng Việt (8 nhóm bắt buộc theo RULE-M03)."""
    if len(records) != len(y_scores):
        raise ValueError("Độ dài records và y_scores không khớp.")

    all_tags = sorted(set(REQUIRED_EVAL_SLICES) | {t for r in records for t in r.slice_tags})
    by_slice: dict[str, dict[str, Any]] = {}

    for tag in all_tags:
        indices = [idx for idx, rec in enumerate(records) if tag in rec.slice_tags]
        if not indices:
            by_slice[tag] = {
                "support": 0,
                "clean_support": 0,
                "toxic_support": 0,
                "precision": None,
                "recall": None,
                "f1_toxic": None,
                "f1_clean": None,
                "macro_f1": None,
                "accuracy": None,
                "fpr": None,
                "fnr": None,
                "roc_auc": None,
                "pr_auc": None,
                "confusion_matrix": {"tn": 0, "fp": 0, "fn": 0, "tp": 0},
            }
            continue

        slice_true = [records[i].label_id for i in indices]
        slice_scores = [y_scores[i] for i in indices]
        by_slice[tag] = compute_classification_metrics(slice_true, slice_scores, threshold)

    return by_slice


def _compute_percentile(sorted_values: list[float], percentile: float) -> float:
    """Tính phân vị tuyến tính (p50, p95) thuần stdlib."""
    if not sorted_values:
        return 0.0
    if len(sorted_values) == 1:
        return sorted_values[0]
    pos = (len(sorted_values) - 1) * (percentile / 100.0)
    low = math.floor(pos)
    high = math.ceil(pos)
    if low == high:
        return sorted_values[low]
    weight = pos - low
    return sorted_values[low] * (1.0 - weight) + sorted_values[high] * weight


def _require_training_deps() -> tuple[Any, ...]:
    """Nạp lười scikit-learn và joblib chỉ khi chạy huấn luyện (giữ CI nhẹ không cần sklearn)."""
    try:
        import joblib
        import sklearn
        from sklearn.calibration import CalibratedClassifierCV
        from sklearn.feature_extraction.text import TfidfVectorizer
        from sklearn.linear_model import LogisticRegression
        from sklearn.model_selection import StratifiedKFold
        from sklearn.pipeline import FeatureUnion, Pipeline
        from sklearn.svm import LinearSVC
    except ImportError as exc:
        raise RuntimeError(
            "Thiếu thư viện huấn luyện ML (scikit-learn/joblib). "
            "Cài đặt bằng: pip install -r requirements-train.txt"
        ) from exc

    return (
        joblib,
        sklearn,
        CalibratedClassifierCV,
        TfidfVectorizer,
        LogisticRegression,
        StratifiedKFold,
        FeatureUnion,
        Pipeline,
        LinearSVC,
    )


def build_baseline_pipeline(
    model_name: str,
    *,
    seed: int = DEFAULT_SEED,
    min_df: int = DEFAULT_MIN_DF,
    max_features_word: int = DEFAULT_MAX_FEATURES_WORD,
    max_features_char: int = DEFAULT_MAX_FEATURES_CHAR,
    cv_folds: int = DEFAULT_CV_FOLDS,
) -> Any:
    """Dựng Pipeline thuần scikit-learn (không lambda custom) để load độc lập tại P4-06."""
    if model_name not in MODEL_REGISTRY:
        raise ValueError(f"model_name không hợp lệ: {model_name}")

    (
        _joblib,
        _sklearn,
        CalibratedClassifierCV,
        TfidfVectorizer,
        LogisticRegression,
        StratifiedKFold,
        FeatureUnion,
        Pipeline,
        LinearSVC,
    ) = _require_training_deps()

    features = FeatureUnion(
        transformer_list=[
            (
                "word_tfidf",
                TfidfVectorizer(
                    analyzer="word",
                    ngram_range=(1, 2),
                    sublinear_tf=True,
                    min_df=min_df,
                    max_features=max_features_word,
                    lowercase=False,
                    token_pattern=_WORD_TOKEN_PATTERN,
                ),
            ),
            (
                "char_tfidf",
                TfidfVectorizer(
                    analyzer="char_wb",
                    ngram_range=(3, 5),
                    sublinear_tf=True,
                    min_df=min_df,
                    max_features=max_features_char,
                    lowercase=False,
                ),
            ),
        ]
    )

    if model_name == "tfidf_logreg":
        classifier = LogisticRegression(
            class_weight="balanced",
            max_iter=1000,
            random_state=seed,
        )
    else:
        # Fit FeatureUnion 1 lần trên 100% train trước CalibratedClassifierCV(cv=5): giữ 0 leakage
        # val/test (RULE-M01) và tránh lưu 5 bản sao vectorizer làm tăng ~5x model.joblib & latency.
        base_svm = LinearSVC(
            class_weight="balanced",
            dual="auto",
            max_iter=2000,
            random_state=seed,
        )
        cv_splitter = StratifiedKFold(n_splits=cv_folds, shuffle=True, random_state=seed)
        classifier = CalibratedClassifierCV(
            estimator=base_svm,
            cv=cv_splitter,
            method="sigmoid",
        )

    return Pipeline(
        steps=[
            ("features", features),
            ("classifier", classifier),
        ]
    )


def predict_toxic_probabilities(pipeline: Any, texts: list[str]) -> list[float]:
    """Dự đoán xác suất TOXIC nằm chặt trong [0.0, 1.0] tương thích toxicity_score."""
    if not texts:
        return []
    classes = list(pipeline.classes_)
    if 1 not in classes:
        raise RuntimeError(f"Pipeline không có nhãn lớp dương 1 (TOXIC): classes={classes}")
    pos_idx = classes.index(1)
    raw_probs = pipeline.predict_proba(texts)[:, pos_idx]
    return [min(1.0, max(0.0, float(p))) for p in raw_probs]


def benchmark_cpu_latency(
    pipeline: Any,
    records: list[ProcessedRecord],
    *,
    num_samples: int = DEFAULT_LATENCY_SAMPLES,
    seed: int = DEFAULT_SEED,
) -> dict[str, Any]:
    """Đo độ trễ suy luận CPU từng mẫu (batch_size=1) trả p50_ms, p95_ms, mean_ms."""
    if not records or num_samples <= 0:
        empty_stats = {"p50_ms": 0.0, "p95_ms": 0.0, "mean_ms": 0.0, "min_ms": 0.0, "max_ms": 0.0}
        return {"num_samples": 0, "predict_only": empty_stats, "end_to_end": empty_stats}

    indices = list(range(len(records)))
    rng = random.Random(seed)
    rng.shuffle(indices)
    chosen = [records[i] for i in indices[: min(num_samples, len(records))]]

    classes = list(pipeline.classes_)
    pos_idx = classes.index(1)

    # Khởi động ấm (warmup) tránh lệch do lazy init nội bộ
    warmup_count = min(10, len(chosen))
    for rec in chosen[:warmup_count]:
        _ = float(pipeline.predict_proba([rec.normalized_text])[0, pos_idx])

    predict_only_ms: list[float] = []
    for rec in chosen:
        t0 = time.perf_counter()
        _ = float(pipeline.predict_proba([rec.normalized_text])[0, pos_idx])
        predict_only_ms.append((time.perf_counter() - t0) * 1000.0)

    end_to_end_ms: list[float] = []
    for rec in chosen:
        t0 = time.perf_counter()
        norm = normalize_text(rec.raw_text).normalized_text
        _ = float(pipeline.predict_proba([norm])[0, pos_idx])
        end_to_end_ms.append((time.perf_counter() - t0) * 1000.0)

    def _summarize_ms(values: list[float]) -> dict[str, float]:
        ordered = sorted(values)
        return {
            "p50_ms": round(_compute_percentile(ordered, 50.0), 4),
            "p95_ms": round(_compute_percentile(ordered, 95.0), 4),
            "mean_ms": round(sum(ordered) / len(ordered), 4),
            "min_ms": round(ordered[0], 4),
            "max_ms": round(ordered[-1], 4),
        }

    return {
        "num_samples": len(chosen),
        "predict_only": _summarize_ms(predict_only_ms),
        "end_to_end": _summarize_ms(end_to_end_ms),
    }


def _write_predictions_jsonl(
    path: Path,
    records: list[ProcessedRecord],
    y_scores: list[float],
    threshold: float,
) -> None:
    with path.open("w", encoding="utf-8", newline="\n") as fh:
        for rec, prob in zip(records, y_scores):
            row = {
                "sample_id": rec.sample_id,
                "label_id": rec.label_id,
                "prob_toxic": round(float(prob), 6),
                "pred_label_id": 1 if prob >= threshold else 0,
                "slice_tags": rec.slice_tags,
                "original_label": rec.original_label,
                "source": rec.source,
            }
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def _resolve_selected_models(models_arg: str) -> list[str]:
    mapping = {
        "logreg": ["tfidf_logreg"],
        "svm": ["tfidf_linear_svm"],
        "both": ["tfidf_logreg", "tfidf_linear_svm"],
    }
    if models_arg not in mapping:
        raise ValueError(f"Tham số --models không hợp lệ: {models_arg}")
    return mapping[models_arg]


def train_and_evaluate_baselines(
    *,
    data_dir: Path = DEFAULT_DATA_DIR,
    output_dir: Path = DEFAULT_OUTPUT_DIR,
    seed: int = DEFAULT_SEED,
    models: str = "both",
    min_df: int = DEFAULT_MIN_DF,
    max_features_word: int = DEFAULT_MAX_FEATURES_WORD,
    max_features_char: int = DEFAULT_MAX_FEATURES_CHAR,
    cv_folds: int = DEFAULT_CV_FOLDS,
    latency_samples: int = DEFAULT_LATENCY_SAMPLES,
    threshold_metric: str = "macro_f1",
) -> dict[str, Any]:
    """Chạy toàn bộ pipeline huấn luyện, chọn ngưỡng trên val, đánh giá test & xuất artifact."""
    if min_df < 1:
        raise ValueError(f"min_df phải >= 1, nhận được: {min_df}")
    if max_features_word < 1 or max_features_char < 1:
        raise ValueError("max_features_word và max_features_char phải >= 1.")
    if cv_folds < 2:
        raise ValueError(f"cv_folds phải >= 2, nhận được: {cv_folds}")

    joblib, sklearn, *_rest = _require_training_deps()
    selected_models = _resolve_selected_models(models)

    split_paths = {name: data_dir / f"{name}.jsonl" for name in _SPLIT_NAMES}
    splits = {name: load_processed_split(path) for name, path in split_paths.items()}

    # Chặn sớm fail-closed nếu phát hiện Data Leakage giữa train / val / test (RULE-M01)
    leakage_audit = verify_split_anti_leakage(splits)

    train_records = splits["train"]
    val_records = splits["val"]
    test_records = splits["test"]

    x_train = [r.normalized_text for r in train_records]
    y_train = [r.label_id for r in train_records]
    x_val = [r.normalized_text for r in val_records]
    y_val = [r.label_id for r in val_records]
    x_test = [r.normalized_text for r in test_records]
    y_test = [r.label_id for r in test_records]

    train_pos = sum(y_train)
    train_neg = len(y_train) - train_pos
    if train_pos == 0 or train_neg == 0:
        raise ValueError("Tập train phải chứa cả hai lớp CLEAN (0) và TOXIC (1).")
    val_pos = sum(y_val)
    val_neg = len(y_val) - val_pos
    if val_pos == 0 or val_neg == 0:
        raise ValueError(
            "Tập val phải chứa cả hai lớp CLEAN (0) và TOXIC (1) để quét ngưỡng và chọn mô hình."
        )
    if "tfidf_linear_svm" in selected_models and min(train_pos, train_neg) < cv_folds:
        raise ValueError(
            f"Số mẫu lớp thiểu số trong train ({min(train_pos, train_neg)}) "
            f"nhỏ hơn cv_folds ({cv_folds}) cho CalibratedClassifierCV."
        )

    dataset_info = {
        "data_dir": str(data_dir),
        "train_size": len(train_records),
        "val_size": len(val_records),
        "test_size": len(test_records),
        "train_toxic_count": train_pos,
        "train_clean_count": train_neg,
        "files_sha256": {
            name: _compute_file_sha256(path) for name, path in split_paths.items()
        },
    }

    output_dir.mkdir(parents=True, exist_ok=True)
    comparison_models: dict[str, Any] = {}

    for model_name in selected_models:
        spec = MODEL_REGISTRY[model_name]
        pipeline = build_baseline_pipeline(
            model_name,
            seed=seed,
            min_df=min_df,
            max_features_word=max_features_word,
            max_features_char=max_features_char,
            cv_folds=cv_folds,
        )

        # CHỈ fit toàn bộ FeatureUnion + Classifier trên train.jsonl (RULE-M01)
        fit_start = time.perf_counter()
        pipeline.fit(x_train, y_train)
        fit_seconds = round(time.perf_counter() - fit_start, 4)

        val_probs = predict_toxic_probabilities(pipeline, x_val)
        test_probs = predict_toxic_probabilities(pipeline, x_test)

        # Quét ngưỡng tối ưu CHỈ trên val.jsonl (tuyệt đối không nhìn test.jsonl)
        threshold_sweep = sweep_optimal_threshold(
            y_val,
            val_probs,
            metric=threshold_metric,
            min_threshold=DEFAULT_THRESHOLD_MIN,
            max_threshold=DEFAULT_THRESHOLD_MAX,
            step=DEFAULT_THRESHOLD_STEP,
        )
        optimal_threshold = float(threshold_sweep["best_threshold"])

        val_at_opt = compute_classification_metrics(y_val, val_probs, optimal_threshold)
        val_at_def = compute_classification_metrics(y_val, val_probs, DEFAULT_THRESHOLD)
        val_by_slice = compute_slice_metrics(val_records, val_probs, optimal_threshold)

        test_at_opt = compute_classification_metrics(y_test, test_probs, optimal_threshold)
        test_at_def = compute_classification_metrics(y_test, test_probs, DEFAULT_THRESHOLD)
        test_by_slice = compute_slice_metrics(test_records, test_probs, optimal_threshold)

        latency_cpu = benchmark_cpu_latency(
            pipeline,
            test_records,
            num_samples=latency_samples,
            seed=seed,
        )

        model_dir = output_dir / model_name
        model_dir.mkdir(parents=True, exist_ok=True)
        model_path = model_dir / "model.joblib"
        metadata_path = model_dir / "metadata.json"
        metrics_path = model_dir / "metrics.json"
        pred_val_path = model_dir / "predictions_val.jsonl"
        pred_test_path = model_dir / "predictions_test.jsonl"

        joblib.dump(pipeline, model_path, compress=3)

        trained_at = datetime.now(timezone.utc).isoformat()
        feature_config = {
            "word_ngram_range": [1, 2],
            "char_ngram_range": [3, 5],
            "char_analyzer": "char_wb",
            "sublinear_tf": True,
            "min_df": min_df,
            "max_features_word": max_features_word,
            "max_features_char": max_features_char,
            "cv_folds": cv_folds if model_name == "tfidf_linear_svm" else None,
        }

        metadata: dict[str, Any] = {
            "schema_version": "1.0",
            "model_name": model_name,
            "model_version": spec["model_version"],
            "algorithm": spec["algorithm"],
            "seed": seed,
            "threshold": optimal_threshold,
            "default_threshold": DEFAULT_THRESHOLD,
            "threshold_tuning_metric": threshold_metric,
            "label_mapping": dict(LABEL_TO_ID),
            "id_to_label": {str(k): v for k, v in ID_TO_LABEL.items()},
            "normalizer_version": NORMALIZER_VERSION,
            "feature_config": feature_config,
            "dataset_info": dataset_info,
            "fit_seconds": fit_seconds,
            "sklearn_version": sklearn.__version__,
            "python_version": sys.version.split()[0],
            "trained_at": trained_at,
        }
        metadata_path.write_text(
            json.dumps(metadata, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )

        metrics_payload: dict[str, Any] = {
            "schema_version": "1.0",
            "model_name": model_name,
            "model_version": spec["model_version"],
            "seed": seed,
            "fit_seconds": fit_seconds,
            "optimal_threshold": optimal_threshold,
            "default_threshold": DEFAULT_THRESHOLD,
            "threshold_sweep": threshold_sweep,
            "val": {
                "at_optimal_threshold": val_at_opt,
                "at_default_threshold": val_at_def,
                "by_slice": val_by_slice,
            },
            "test": {
                "at_optimal_threshold": test_at_opt,
                "at_default_threshold": test_at_def,
                "by_slice": test_by_slice,
            },
            "latency_cpu": latency_cpu,
            "leakage_audit": leakage_audit,
        }
        metrics_path.write_text(
            json.dumps(metrics_payload, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )

        _write_predictions_jsonl(pred_val_path, val_records, val_probs, optimal_threshold)
        _write_predictions_jsonl(pred_test_path, test_records, test_probs, optimal_threshold)

        comparison_models[model_name] = {
            "model_version": spec["model_version"],
            "algorithm": spec["algorithm"],
            "fit_seconds": fit_seconds,
            "optimal_threshold": optimal_threshold,
            "val_at_optimal_threshold": val_at_opt,
            "val_at_default_threshold": val_at_def,
            "test_at_optimal_threshold": test_at_opt,
            "test_at_default_threshold": test_at_def,
            "test_by_slice": test_by_slice,
            "latency_cpu": latency_cpu,
            "artifacts": {
                "model": f"{model_name}/model.joblib",
                "metadata": f"{model_name}/metadata.json",
                "metrics": f"{model_name}/metrics.json",
                "predictions_val": f"{model_name}/predictions_val.jsonl",
                "predictions_test": f"{model_name}/predictions_test.jsonl",
            },
        }

    # Tự động chọn mô hình baseline tốt nhất CHỈ dựa trên tập val + tie-break tất định (RULE-M01)
    def _selection_rank(name: str) -> tuple[float, float, float, float, int]:
        entry = comparison_models[name]
        val_m = entry["val_at_optimal_threshold"]
        val_macro_f1 = val_m["macro_f1"] if val_m["macro_f1"] is not None else 0.0
        val_f1_toxic = val_m["f1_toxic"] if val_m["f1_toxic"] is not None else 0.0
        val_pr_auc = val_m["pr_auc"] if val_m["pr_auc"] is not None else 0.0
        val_roc_auc = val_m["roc_auc"] if val_m["roc_auc"] is not None else 0.0
        return (
            val_macro_f1,
            val_f1_toxic,
            val_pr_auc,
            val_roc_auc,
            -selected_models.index(name),
        )

    best_model_name = max(selected_models, key=_selection_rank)
    best_entry = comparison_models[best_model_name]

    # Xuất bản sao mô hình thắng sang đường dẫn ổn định phục vụ P4-06 (baseline_predictor.py)
    best_model_dst = output_dir / "best_model.joblib"
    best_metadata_dst = output_dir / "best_metadata.json"
    shutil.copy2(output_dir / best_model_name / "model.joblib", best_model_dst)
    shutil.copy2(output_dir / best_model_name / "metadata.json", best_metadata_dst)

    comparison: dict[str, Any] = {
        "schema_version": "1.0",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "seed": seed,
        "selection_criterion": "val.at_optimal_threshold.macro_f1",
        "threshold_tuning_metric": threshold_metric,
        "best_model": best_model_name,
        "best_model_version": best_entry["model_version"],
        "best_threshold": best_entry["optimal_threshold"],
        "best_artifacts": {
            "model": best_model_dst.name,
            "metadata": best_metadata_dst.name,
            "source_dir": best_model_name,
        },
        "dataset_info": dataset_info,
        "leakage_audit": leakage_audit,
        "models": comparison_models,
    }

    comparison_path = output_dir / "baseline_comparison.json"
    comparison_path.write_text(
        json.dumps(comparison, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return comparison


def _parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "Huấn luyện & đánh giá Baseline TF-IDF + Logistic Regression / Linear SVM "
            "chống Data Leakage (RULE-M01, RULE-M02, RULE-M03) cho ViKids."
        )
    )
    parser.add_argument(
        "--data-dir",
        type=Path,
        default=DEFAULT_DATA_DIR,
        help=(
            "Thư mục chứa train.jsonl, val.jsonl, test.jsonl "
            "(mặc định: ai-service/data/processed)."
        ),
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Thư mục lưu artifact baseline (mặc định: ai-service/artifacts/baseline).",
    )
    parser.add_argument(
        "--seed",
        type=int,
        default=DEFAULT_SEED,
        help="Seed cố định bảo đảm tái lập 100%% (mặc định: 42).",
    )
    parser.add_argument(
        "--models",
        choices=("logreg", "svm", "both"),
        default="both",
        help="Chọn mô hình huấn luyện: logreg, svm hoặc both (mặc định: both).",
    )
    parser.add_argument(
        "--min-df",
        type=int,
        default=DEFAULT_MIN_DF,
        help="Tần suất tài liệu tối thiểu cho TF-IDF (mặc định: 2).",
    )
    parser.add_argument(
        "--max-features-word",
        type=int,
        default=DEFAULT_MAX_FEATURES_WORD,
        help="Số đặc trưng tối đa nhánh Word TF-IDF (mặc định: 100000).",
    )
    parser.add_argument(
        "--max-features-char",
        type=int,
        default=DEFAULT_MAX_FEATURES_CHAR,
        help="Số đặc trưng tối đa nhánh Char-wb TF-IDF (mặc định: 100000).",
    )
    parser.add_argument(
        "--cv-folds",
        type=int,
        default=DEFAULT_CV_FOLDS,
        help="Số fold StratifiedKFold hiệu chỉnh xác suất LinearSVC (mặc định: 5).",
    )
    parser.add_argument(
        "--latency-samples",
        type=int,
        default=DEFAULT_LATENCY_SAMPLES,
        help="Số mẫu test đo latency suy luận CPU batch_size=1 (mặc định: 200).",
    )
    parser.add_argument(
        "--threshold-metric",
        choices=("macro_f1", "f1_toxic"),
        default="macro_f1",
        help="Chỉ số tối ưu khi quét ngưỡng trên val.jsonl (mặc định: macro_f1).",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = _parse_args(argv)
    comparison = train_and_evaluate_baselines(
        data_dir=args.data_dir,
        output_dir=args.output_dir,
        seed=args.seed,
        models=args.models,
        min_df=args.min_df,
        max_features_word=args.max_features_word,
        max_features_char=args.max_features_char,
        cv_folds=args.cv_folds,
        latency_samples=args.latency_samples,
        threshold_metric=args.threshold_metric,
    )
    print(json.dumps(comparison, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
