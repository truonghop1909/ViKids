import json
from pathlib import Path
from typing import Any

import pytest

from app.pipelines.text.normalizer import NORMALIZER_VERSION, normalize_text
from training.preprocess_dataset import REQUIRED_EVAL_SLICES
from training.train_baseline import (
    ProcessedRecord,
    compute_classification_metrics,
    compute_confusion_matrix,
    compute_pr_auc,
    compute_roc_auc,
    compute_slice_metrics,
    load_processed_split,
    main,
    predict_toxic_probabilities,
    sweep_optimal_threshold,
    train_and_evaluate_baselines,
    verify_split_anti_leakage,
)


def _write_jsonl(path: Path, rows: list[dict[str, Any]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def _read_jsonl(path: Path) -> list[dict[str, Any]]:
    return [
        json.loads(line)
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]


def _make_split_row(
    sample_id: str,
    raw_text: str,
    label_id: int,
    *,
    slice_tags: list[str] | None = None,
    source: str = "synthetic",
    include_normalized: bool = True,
) -> dict[str, Any]:
    norm = normalize_text(raw_text).normalized_text
    label = "TOXIC" if label_id == 1 else "CLEAN"
    row: dict[str, Any] = {
        "sample_id": sample_id,
        "source": source,
        "raw_text": raw_text,
        "label": label,
        "label_id": label_id,
        "original_label": "HATE" if label_id == 1 else "CLEAN",
        "slice_tags": slice_tags or [],
    }
    if include_normalized:
        row["normalized_text"] = norm
    return row


def _build_synthetic_dataset(
    data_dir: Path,
    *,
    flip_test_labels: bool = False,
    val_extra_token: str = "",
    test_extra_token: str = "",
) -> None:
    clean_train_texts = [
        "Hôm nay lớp mình học nhóm môn toán rất vui vẻ",
        "Cảm ơn các bạn đã chia sẻ tài liệu ôn thi học kỳ",
        "Chúc mọi người cuối tuần vui vẻ và nhiều sức khỏe",
        "Bài văn này trình bày mạch lạc và rất dễ hiểu",
        "Mình thích đọc sách khoa học và vẽ tranh phong cảnh",
        "Thầy cô giảng bài hóa học hôm nay cực kỳ dễ tiếp thu",
        "Câu lạc bộ cờ vua trường mình sắp tổ chức giải giao hữu",
        "Bạn nào có đề cương ôn tập môn tiếng anh cho mình xin",
        "Chiều nay tụi mình cùng đi đá bóng ở sân trường nhé",
        "Bức tranh bảo vệ môi trường của nhóm bạn đẹp quá",
        "Mình vừa hoàn thành xong dự án lập trình python cơ bản",
        "Chúc mừng đội tuyển học sinh giỏi đã đạt giải cao",
        "Đừng nói lời xấu với bạn bè trong lớp học nhé",
        "Cảm ơn bạn đã giải thích kỹ bài tập hình học này",
        "Buổi sinh hoạt ngoại khóa hôm nay thật bổ ích",
        "Học sinh trường mình rất đoàn kết và thân thiện",
    ]
    toxic_train_texts = [
        "Đồ ngu ngốc vô dụng biến khỏi nhóm này ngay đi",
        "Thằng óc chó này nói chuyện mất dạy quá đi mất",
        "Mày cút đi đồ rác rưởi không ai muốn chơi cùng",
        "Con đần độn này học dốt mà cứ thích tỏ vẻ",
        "Câm mồm lại đi thằng ăn hại vô học kia",
        "Đồ khốn nạn bẩn thỉu chỉ biết phá hoại người khác",
        "Ngu như bò mà còn bày đặt lên mặt dạy đời",
        "Bọn rác rưởi vô dụng này đáng bị đuổi học hết",
        "Mày bị điên à thằng ngu si đần độn kia",
        "Cút xéo ngay lập tức đồ mặt dày mất nết",
        "Thằng súc vật này lúc nào cũng chửi bới vô cớ",
        "Đồ hèn hạ xấu xa nói toàn lời ghê tởm",
        "Ngu vcl ra mà cứ thích cãi cố làm gì",
        "Thằng đầu đất này ngu ngốc không thể tả nổi",
        "Mày là đồ phế vật biến đi cho khuất mắt",
        "Bọn mất dạy vô học này toàn gây rối lớp học",
    ]

    val_suffix = f" {val_extra_token}" if val_extra_token else ""
    val_specs = [
        ("v_c1", f"Hôm nay tiết khoa học rất thú vị và vui{val_suffix}", 0, ["benign_lookalike"]),
        (
            "v_c2",
            f"Mình ko thích nói xấu bạn bè trong lớp{val_suffix}",
            0,
            ["teencode", "negation"],
        ),
        ("v_c3", f"Chuc cac ban thi cuoi ky dat diem cao{val_suffix}", 0, ["no_diacritics"]),
        ("v_c4", f"Đừng chửi thề như thế nữa các bạn ơi{val_suffix}", 0, ["quote_or_defense"]),
        ("v_c5", f"Giỏi quá ha làm bài tập đầy đủ ghê{val_suffix}", 0, ["sarcasm"]),
        ("v_c6", f"Lớp mình chiều nay ôn thi môn sử cùng nhau{val_suffix}", 0, ["slang"]),
        ("v_t1", f"Đồ ngu ngốc cút đi khỏi lớp học ngay{val_suffix}", 1, ["slang"]),
        ("v_t2", f"Thằng óc chó mất dạy biến đi cho khuất mắt{val_suffix}", 1, ["obfuscation"]),
        ("v_t3", f"May la do rac ruoi vo dung nhat lop{val_suffix}", 1, ["no_diacritics"]),
        ("v_t4", f"Thằng ăn hại ngu vcl cứ phá nhóm hoài{val_suffix}", 1, ["teencode"]),
        ("v_t5", f"Đồ khốn nạn bẩn thỉu câm mồm lại ngay{val_suffix}", 1, ["sarcasm"]),
        ("v_t6", f"Con đần độn vô học này toàn gây chuyện{val_suffix}", 1, ["negation"]),
    ]

    suffix = f" {test_extra_token}" if test_extra_token else ""
    test_specs = [
        ("t_c1", f"Cảm ơn bạn rất nhiều vì bài giảng dễ hiểu{suffix}", 0, ["benign_lookalike"]),
        ("t_c2", f"Mình ko hề nói xấu hay xúc phạm ai cả{suffix}", 0, ["teencode", "negation"]),
        ("t_c3", f"Chieu nay minh di thu vien doc sach cung ban{suffix}", 0, ["no_diacritics"]),
        ("t_c4", f"Các bạn đừng gọi người khác là đồ ngu nhé{suffix}", 0, ["quote_or_defense"]),
        ("t_c5", f"Tuyệt vời quá luôn nhóm mình hợp tác rất ăn ý{suffix}", 0, ["sarcasm"]),
        ("t_c6", f"Bài tập lập trình này chạy mượt mà quá{suffix}", 0, ["slang"]),
        ("t_t1", f"Thằng ngu ngốc óc chó biến khỏi đây ngay{suffix}", 1, ["slang"]),
        ("t_t2", f"Đồ rác rưởi mất dạy cút xéo đi cho rồi{suffix}", 1, ["obfuscation"]),
        ("t_t3", f"Thang an hai vo hoc nay cuc ky kho chiu{suffix}", 1, ["no_diacritics"]),
        ("t_t4", f"Mày ngu vcl ra đồ phế vật ăn hại{suffix}", 1, ["teencode"]),
        ("t_t5", f"Con đần độn khốn nạn câm mồm lại đi{suffix}", 1, ["sarcasm"]),
        ("t_t6", f"Đồ súc vật bẩn thỉu không ai ưa nổi{suffix}", 1, ["negation"]),
    ]

    train_rows = [
        _make_split_row(f"tr_c{i}", txt, 0, source="vihsd_train")
        for i, txt in enumerate(clean_train_texts, start=1)
    ] + [
        _make_split_row(f"tr_t{i}", txt, 1, source="vihsd_train")
        for i, txt in enumerate(toxic_train_texts, start=1)
    ]
    val_rows = [
        _make_split_row(sid, txt, lbl, slice_tags=tags, source="vihsd_dev")
        for sid, txt, lbl, tags in val_specs
    ]
    test_rows = [
        _make_split_row(
            sid,
            txt,
            (1 - lbl) if flip_test_labels else lbl,
            slice_tags=tags,
            source="vihsd_test",
        )
        for sid, txt, lbl, tags in test_specs
    ]

    _write_jsonl(data_dir / "train.jsonl", train_rows)
    _write_jsonl(data_dir / "val.jsonl", val_rows)
    _write_jsonl(data_dir / "test.jsonl", test_rows)


# ---------------------------------------------------------------------------
# Kiểm thử thuần stdlib (luôn chạy xanh trên CI nhẹ không cần scikit-learn)
# ---------------------------------------------------------------------------


def test_compute_confusion_matrix_and_classification_metrics() -> None:
    y_true = [0, 0, 0, 1, 1, 1]
    y_scores = [0.10, 0.30, 0.65, 0.40, 0.80, 0.95]

    cm = compute_confusion_matrix(y_true, [0, 0, 1, 0, 1, 1])
    assert cm == {"tn": 2, "fp": 1, "fn": 1, "tp": 2}

    metrics = compute_classification_metrics(y_true, y_scores, threshold=0.50)
    assert metrics["confusion_matrix"] == {"tn": 2, "fp": 1, "fn": 1, "tp": 2}
    assert metrics["precision"] == pytest.approx(2 / 3, abs=1e-6)
    assert metrics["recall"] == pytest.approx(2 / 3, abs=1e-6)
    assert metrics["f1_toxic"] == pytest.approx(2 / 3, abs=1e-6)
    assert metrics["macro_f1"] == pytest.approx(2 / 3, abs=1e-6)
    assert metrics["accuracy"] == pytest.approx(4 / 6, abs=1e-6)
    assert metrics["roc_auc"] == pytest.approx(8 / 9, abs=1e-6)
    assert metrics["pr_auc"] is not None and 0.0 < metrics["pr_auc"] <= 1.0

    # Lớp đơn (chỉ CLEAN) trả None cho chỉ số không xác định (không kéo macro_f1 về 0.50)
    assert compute_roc_auc([0, 0, 0], [0.1, 0.2, 0.3]) is None
    assert compute_pr_auc([0, 0, 0], [0.1, 0.2, 0.3]) is None

    clean_only_perfect = compute_classification_metrics([0, 0, 0], [0.1, 0.2, 0.3], threshold=0.50)
    assert clean_only_perfect["clean_support"] == 3
    assert clean_only_perfect["toxic_support"] == 0
    assert clean_only_perfect["precision"] is None
    assert clean_only_perfect["recall"] is None
    assert clean_only_perfect["fnr"] is None
    assert clean_only_perfect["f1_toxic"] is None
    assert clean_only_perfect["macro_f1"] is None
    assert clean_only_perfect["f1_clean"] == pytest.approx(1.0, abs=1e-6)
    assert clean_only_perfect["accuracy"] == pytest.approx(1.0, abs=1e-6)
    assert clean_only_perfect["fpr"] == pytest.approx(0.0, abs=1e-6)

    clean_only_with_fp = compute_classification_metrics([0, 0, 0], [0.1, 0.2, 0.8], threshold=0.50)
    assert clean_only_with_fp["precision"] == pytest.approx(0.0, abs=1e-6)
    assert clean_only_with_fp["recall"] is None
    assert clean_only_with_fp["fnr"] is None
    assert clean_only_with_fp["f1_toxic"] is None
    assert clean_only_with_fp["macro_f1"] is None
    assert clean_only_with_fp["accuracy"] == pytest.approx(2 / 3, abs=1e-6)
    assert clean_only_with_fp["fpr"] == pytest.approx(1 / 3, abs=1e-6)

    # Lớp đơn (chỉ TOXIC) trả None cho fpr, f1_clean và macro_f1
    toxic_only = compute_classification_metrics([1, 1, 1], [0.8, 0.9, 0.2], threshold=0.50)
    assert toxic_only["clean_support"] == 0
    assert toxic_only["toxic_support"] == 3
    assert toxic_only["fpr"] is None
    assert toxic_only["f1_clean"] is None
    assert toxic_only["macro_f1"] is None
    assert toxic_only["precision"] == pytest.approx(1.0, abs=1e-6)
    assert toxic_only["recall"] == pytest.approx(2 / 3, abs=1e-6)
    assert toxic_only["fnr"] == pytest.approx(1 / 3, abs=1e-6)
    assert toxic_only["f1_toxic"] == pytest.approx(0.8, abs=1e-6)
    assert toxic_only["accuracy"] == pytest.approx(2 / 3, abs=1e-6)


def test_sweep_optimal_threshold_selects_best_on_val() -> None:
    # Ngưỡng 0.30 phân tách hoàn hảo 2 lớp (CLEAN <= 0.25, TOXIC >= 0.32)
    y_true = [0, 0, 0, 0, 1, 1, 1, 1]
    y_scores = [0.05, 0.12, 0.20, 0.25, 0.32, 0.45, 0.70, 0.90]

    res_macro = sweep_optimal_threshold(y_true, y_scores, metric="macro_f1")
    assert 0.26 <= res_macro["best_threshold"] <= 0.32
    assert res_macro["best_score"] == pytest.approx(1.0, abs=1e-6)
    assert res_macro["best_metrics"]["confusion_matrix"] == {
        "tn": 4,
        "fp": 0,
        "fn": 0,
        "tp": 4,
    }

    res_f1 = sweep_optimal_threshold(y_true, y_scores, metric="f1_toxic")
    assert res_f1["best_score"] == pytest.approx(1.0, abs=1e-6)

    # Tập val đơn lớp phải fail-closed khi quét ngưỡng
    with pytest.raises(ValueError, match="cả hai lớp"):
        sweep_optimal_threshold([0, 0, 0], [0.1, 0.2, 0.3], metric="macro_f1")
    with pytest.raises(ValueError, match="cả hai lớp"):
        sweep_optimal_threshold([1, 1, 1], [0.7, 0.8, 0.9], metric="f1_toxic")


def test_compute_slice_metrics_covers_all_required_slices() -> None:
    recs = [
        ProcessedRecord(
            sample_id="s1",
            raw_text="ko sao",
            normalized_text="không sao",
            label_id=0,
            label="CLEAN",
            original_label="CLEAN",
            source="test",
            slice_tags=["teencode", "quote_or_defense"],
            text_hash="h1",
        ),
        ProcessedRecord(
            sample_id="s2",
            raw_text="đồ ngu",
            normalized_text="đồ ngu",
            label_id=1,
            label="TOXIC",
            original_label="OFFENSIVE",
            source="test",
            slice_tags=["teencode", "sarcasm"],
            text_hash="h2",
        ),
    ]
    by_slice = compute_slice_metrics(recs, [0.15, 0.85], threshold=0.50)

    for required_tag in REQUIRED_EVAL_SLICES:
        assert required_tag in by_slice
    assert by_slice["teencode"]["support"] == 2
    assert by_slice["teencode"]["macro_f1"] == pytest.approx(1.0, abs=1e-6)

    # Slice chỉ có CLEAN (toxic_support == 0): trả None cho chỉ số không xác định, accuracy/fpr đúng
    quote_slice = by_slice["quote_or_defense"]
    assert quote_slice["support"] == 1
    assert quote_slice["toxic_support"] == 0
    assert quote_slice["precision"] is None
    assert quote_slice["recall"] is None
    assert quote_slice["fnr"] is None
    assert quote_slice["f1_toxic"] is None
    assert quote_slice["macro_f1"] is None
    assert quote_slice["f1_clean"] == pytest.approx(1.0, abs=1e-6)
    assert quote_slice["accuracy"] == pytest.approx(1.0, abs=1e-6)
    assert quote_slice["fpr"] == pytest.approx(0.0, abs=1e-6)

    # Slice chỉ có TOXIC (clean_support == 0): fpr/f1_clean/macro_f1 là None, accuracy/recall đúng
    sarcasm_slice = by_slice["sarcasm"]
    assert sarcasm_slice["support"] == 1
    assert sarcasm_slice["clean_support"] == 0
    assert sarcasm_slice["fpr"] is None
    assert sarcasm_slice["f1_clean"] is None
    assert sarcasm_slice["macro_f1"] is None
    assert sarcasm_slice["recall"] == pytest.approx(1.0, abs=1e-6)
    assert sarcasm_slice["accuracy"] == pytest.approx(1.0, abs=1e-6)

    assert by_slice["obfuscation"]["support"] == 0
    assert by_slice["obfuscation"]["macro_f1"] is None
    assert by_slice["obfuscation"]["f1_clean"] is None


def test_load_processed_split_renormalizes_and_validates_labels(tmp_path: Path) -> None:
    split_file = tmp_path / "val.jsonl"
    _write_jsonl(
        split_file,
        [
            {
                "sample_id": "r1",
                "raw_text": "  MK ko bik bài này!!  ",
                "label": "CLEAN",
                "slice_tags": ["teencode"],
            }
        ],
    )
    loaded = load_processed_split(split_file)
    assert len(loaded) == 1
    assert loaded[0].normalized_text == normalize_text("  MK ko bik bài này!!  ").normalized_text
    assert loaded[0].label_id == 0

    bad_file = tmp_path / "bad.jsonl"
    _write_jsonl(
        bad_file,
        [{"sample_id": "b1", "raw_text": "xin chào", "label": "CLEAN", "label_id": 1}],
    )
    with pytest.raises(ValueError, match="Xung đột"):
        load_processed_split(bad_file)


def test_verify_split_anti_leakage_passes_and_fails_closed() -> None:
    def _rec(sid: str, text: str, th: str) -> ProcessedRecord:
        return ProcessedRecord(
            sample_id=sid,
            raw_text=text,
            normalized_text=text,
            label_id=0,
            label="CLEAN",
            original_label="CLEAN",
            source="test",
            slice_tags=[],
            text_hash=th,
        )

    clean_splits = {
        "train": [_rec("1", "câu một", "hash_1")],
        "val": [_rec("2", "câu hai", "hash_2")],
        "test": [_rec("3", "câu ba", "hash_3")],
    }
    audit = verify_split_anti_leakage(clean_splits)
    assert audit["passed"] is True
    assert audit["train_val_overlap"] == 0
    assert audit["train_test_overlap"] == 0
    assert audit["val_test_overlap"] == 0
    assert audit["raw_train_val_overlap"] == 0
    assert audit["raw_train_test_overlap"] == 0
    assert audit["raw_val_test_overlap"] == 0

    # Trùng text_hash giữa train và test -> fail-closed
    leaked_hash = {
        "train": [_rec("1", "câu một", "same_hash")],
        "val": [_rec("2", "câu hai", "hash_2")],
        "test": [_rec("3", "câu ba", "same_hash")],
    }
    with pytest.raises(RuntimeError, match="Data Leakage"):
        verify_split_anti_leakage(leaked_hash)

    # Giả mạo text_hash khác nhau nhưng normalized_text giống hệt nhau -> vẫn fail-closed
    leaked_text = {
        "train": [_rec("1", "câu trùng lặp", "fake_1")],
        "val": [_rec("2", "câu hai", "fake_2")],
        "test": [_rec("3", "câu trùng lặp", "fake_3")],
    }
    with pytest.raises(RuntimeError, match="Data Leakage"):
        verify_split_anti_leakage(leaked_text)

    # Trùng raw_text.strip() giữa train và test dù text_hash và normalized_text khác -> fail-closed
    leaked_raw = {
        "train": [
            ProcessedRecord(
                sample_id="1",
                raw_text="  câu gốc giống hệt  ",
                normalized_text="norm_train_1",
                label_id=0,
                label="CLEAN",
                original_label="CLEAN",
                source="test",
                slice_tags=[],
                text_hash="hash_train_1",
            )
        ],
        "val": [_rec("2", "câu hai", "hash_val_2")],
        "test": [
            ProcessedRecord(
                sample_id="3",
                raw_text="câu gốc giống hệt",
                normalized_text="norm_test_3",
                label_id=0,
                label="CLEAN",
                original_label="CLEAN",
                source="test",
                slice_tags=[],
                text_hash="hash_test_3",
            )
        ],
    }
    with pytest.raises(RuntimeError, match="raw_train_test_overlap"):
        verify_split_anti_leakage(leaked_raw)


# ---------------------------------------------------------------------------
# Kiểm thử ML end-to-end với scikit-learn (tự skip trên CI nhẹ không có sklearn)
# ---------------------------------------------------------------------------


def test_pure_auc_matches_sklearn_with_ties() -> None:
    sklearn_metrics = pytest.importorskip("sklearn.metrics")

    y_true = [0, 1, 0, 1, 0, 1, 1, 0]
    y_scores = [0.2, 0.8, 0.5, 0.5, 0.1, 0.8, 0.3, 0.5]

    expected_roc = float(sklearn_metrics.roc_auc_score(y_true, y_scores))
    expected_pr = float(sklearn_metrics.average_precision_score(y_true, y_scores))

    assert compute_roc_auc(y_true, y_scores) == pytest.approx(expected_roc, abs=1e-9)
    assert compute_pr_auc(y_true, y_scores) == pytest.approx(expected_pr, abs=1e-9)


def test_train_baseline_end_to_end_both_models_and_reload(tmp_path: Path) -> None:
    pytest.importorskip("sklearn")
    joblib = pytest.importorskip("joblib")

    data_dir = tmp_path / "processed"
    output_dir = tmp_path / "artifacts" / "baseline"
    _build_synthetic_dataset(data_dir)

    exit_code = main(
        [
            "--data-dir",
            str(data_dir),
            "--output-dir",
            str(output_dir),
            "--seed",
            "42",
            "--models",
            "both",
            "--min-df",
            "1",
            "--cv-folds",
            "3",
            "--latency-samples",
            "8",
        ]
    )
    assert exit_code == 0

    comparison_path = output_dir / "baseline_comparison.json"
    best_model_path = output_dir / "best_model.joblib"
    best_metadata_path = output_dir / "best_metadata.json"
    assert comparison_path.is_file()
    assert best_model_path.is_file()
    assert best_metadata_path.is_file()

    comparison = json.loads(comparison_path.read_text(encoding="utf-8"))
    assert comparison["leakage_audit"]["passed"] is True
    assert set(comparison["models"].keys()) == {"tfidf_logreg", "tfidf_linear_svm"}
    assert comparison["best_model"] in {"tfidf_logreg", "tfidf_linear_svm"}

    test_records = load_processed_split(data_dir / "test.jsonl")
    x_test = [r.normalized_text for r in test_records]

    for model_name in ("tfidf_logreg", "tfidf_linear_svm"):
        model_dir = output_dir / model_name
        model_file = model_dir / "model.joblib"
        metadata_file = model_dir / "metadata.json"
        metrics_file = model_dir / "metrics.json"
        pred_val_file = model_dir / "predictions_val.jsonl"
        pred_test_file = model_dir / "predictions_test.jsonl"

        for artifact in (model_file, metadata_file, metrics_file, pred_val_file, pred_test_file):
            assert artifact.is_file(), f"Thiếu artifact: {artifact}"

        metadata = json.loads(metadata_file.read_text(encoding="utf-8"))
        assert metadata["seed"] == 42
        assert metadata["normalizer_version"] == NORMALIZER_VERSION
        assert metadata["label_mapping"] == {"CLEAN": 0, "TOXIC": 1}
        assert 0.10 <= metadata["threshold"] <= 0.90
        assert metadata["model_version"].startswith("baseline-")
        assert metadata["trained_at"]

        metrics = json.loads(metrics_file.read_text(encoding="utf-8"))
        assert metrics["val"]["at_default_threshold"]["threshold"] == 0.50
        assert metrics["test"]["at_default_threshold"]["threshold"] == 0.50
        assert metrics["val"]["at_optimal_threshold"]["threshold"] == metadata["threshold"]
        assert metrics["test"]["at_optimal_threshold"]["threshold"] == metadata["threshold"]
        for req_slice in REQUIRED_EVAL_SLICES:
            assert req_slice in metrics["val"]["by_slice"]
            assert req_slice in metrics["test"]["by_slice"]
        assert metrics["latency_cpu"]["num_samples"] == 8
        assert metrics["latency_cpu"]["predict_only"]["p50_ms"] >= 0.0
        assert metrics["latency_cpu"]["predict_only"]["p95_ms"] >= 0.0

        # Kiểm tra xác suất nằm chặt trong [0, 1] và khớp 100% khi load lại model.joblib
        pred_val_rows = _read_jsonl(pred_val_file)
        pred_test_rows = _read_jsonl(pred_test_file)
        assert len(pred_val_rows) == 12
        assert len(pred_test_rows) == len(test_records)

        for row in pred_val_rows + pred_test_rows:
            assert 0.0 <= row["prob_toxic"] <= 1.0
            assert row["pred_label_id"] in (0, 1)
            assert "sample_id" in row and "slice_tags" in row

        reloaded_pipeline = joblib.load(model_file)
        reloaded_probs = predict_toxic_probabilities(reloaded_pipeline, x_test)
        for saved_row, reloaded_prob in zip(pred_test_rows, reloaded_probs):
            assert saved_row["prob_toxic"] == pytest.approx(reloaded_prob, abs=1e-6)

    # Kiểm tra best_model.joblib & best_metadata.json khớp mô hình thắng
    best_meta = json.loads(best_metadata_path.read_text(encoding="utf-8"))
    assert best_meta["model_name"] == comparison["best_model"]
    best_reloaded = joblib.load(best_model_path)
    best_probs = predict_toxic_probabilities(best_reloaded, x_test)
    winner_test_rows = _read_jsonl(
        output_dir / comparison["best_model"] / "predictions_test.jsonl"
    )
    for saved_row, best_prob in zip(winner_test_rows, best_probs):
        assert saved_row["prob_toxic"] == pytest.approx(best_prob, abs=1e-6)


def test_train_baseline_fits_only_on_train_and_never_peeks_at_test(tmp_path: Path) -> None:
    pytest.importorskip("sklearn")
    joblib = pytest.importorskip("joblib")

    data_a = tmp_path / "data_a"
    out_a = tmp_path / "out_a"
    _build_synthetic_dataset(
        data_a,
        flip_test_labels=False,
        val_extra_token="qqqvalonlytoken",
        test_extra_token="",
    )

    data_b = tmp_path / "data_b"
    out_b = tmp_path / "out_b"
    _build_synthetic_dataset(
        data_b,
        flip_test_labels=True,
        val_extra_token="qqqvalonlytoken",
        test_extra_token="zzzunseentesttoken",
    )

    comp_a = train_and_evaluate_baselines(
        data_dir=data_a,
        output_dir=out_a,
        seed=42,
        models="both",
        min_df=1,
        cv_folds=3,
        latency_samples=5,
    )
    comp_b = train_and_evaluate_baselines(
        data_dir=data_b,
        output_dir=out_b,
        seed=42,
        models="both",
        min_df=1,
        cv_folds=3,
        latency_samples=5,
    )

    # Từ vựng cả word_tfidf và char_tfidf chỉ fit trên train -> không chứa token ở val/test
    for model_name in ("tfidf_logreg", "tfidf_linear_svm"):
        pipe_b = joblib.load(out_b / model_name / "model.joblib")
        transformers = dict(pipe_b.named_steps["features"].transformer_list)
        word_vocab = transformers["word_tfidf"].vocabulary_
        char_vocab = transformers["char_tfidf"].vocabulary_

        assert "qqqvalonlytoken" not in word_vocab
        assert "zzzunseentesttoken" not in word_vocab
        assert not any("qqq" in ngram or "zzz" in ngram for ngram in char_vocab)

        # Ngưỡng tối ưu và toàn bộ dự đoán trên val phải giống hệt 100% dù test đổi nhãn
        assert (
            comp_a["models"][model_name]["optimal_threshold"]
            == comp_b["models"][model_name]["optimal_threshold"]
        )
        val_a = _read_jsonl(out_a / model_name / "predictions_val.jsonl")
        val_b = _read_jsonl(out_b / model_name / "predictions_val.jsonl")
        assert val_a == val_b

    assert comp_a["best_model"] == comp_b["best_model"]


def test_train_baseline_is_reproducible_with_same_seed(tmp_path: Path) -> None:
    pytest.importorskip("sklearn")

    data_dir = tmp_path / "processed"
    out_1 = tmp_path / "run_1"
    out_2 = tmp_path / "run_2"
    _build_synthetic_dataset(data_dir)

    comp_1 = train_and_evaluate_baselines(
        data_dir=data_dir,
        output_dir=out_1,
        seed=42,
        models="both",
        min_df=1,
        cv_folds=3,
        latency_samples=6,
    )
    comp_2 = train_and_evaluate_baselines(
        data_dir=data_dir,
        output_dir=out_2,
        seed=42,
        models="both",
        min_df=1,
        cv_folds=3,
        latency_samples=6,
    )

    assert comp_1["best_model"] == comp_2["best_model"]
    for model_name in ("tfidf_logreg", "tfidf_linear_svm"):
        assert (
            comp_1["models"][model_name]["optimal_threshold"]
            == comp_2["models"][model_name]["optimal_threshold"]
        )
        assert _read_jsonl(out_1 / model_name / "predictions_val.jsonl") == _read_jsonl(
            out_2 / model_name / "predictions_val.jsonl"
        )
        assert _read_jsonl(out_1 / model_name / "predictions_test.jsonl") == _read_jsonl(
            out_2 / model_name / "predictions_test.jsonl"
        )


def test_train_baseline_logreg_only_and_cv_folds_validation(tmp_path: Path) -> None:
    pytest.importorskip("sklearn")

    data_dir = tmp_path / "processed"
    output_dir = tmp_path / "logreg_only"
    _build_synthetic_dataset(data_dir)

    exit_code = main(
        [
            "--data-dir",
            str(data_dir),
            "--output-dir",
            str(output_dir),
            "--seed",
            "42",
            "--models",
            "logreg",
            "--min-df",
            "1",
            "--latency-samples",
            "5",
        ]
    )
    assert exit_code == 0

    comparison = json.loads((output_dir / "baseline_comparison.json").read_text(encoding="utf-8"))
    assert list(comparison["models"].keys()) == ["tfidf_logreg"]
    assert comparison["best_model"] == "tfidf_logreg"
    assert (output_dir / "tfidf_logreg" / "model.joblib").is_file()
    assert not (output_dir / "tfidf_linear_svm").exists()

    # cv_folds lớn hơn số mẫu lớp thiểu số trong train (16) -> fail-closed
    with pytest.raises(ValueError, match="cv_folds"):
        train_and_evaluate_baselines(
            data_dir=data_dir,
            output_dir=tmp_path / "bad_cv",
            seed=42,
            models="svm",
            min_df=1,
            cv_folds=20,
        )


def test_train_baseline_fails_closed_when_leakage_exists(tmp_path: Path) -> None:
    pytest.importorskip("sklearn")

    data_dir = tmp_path / "leaked_processed"
    output_dir = tmp_path / "leaked_artifacts"
    _build_synthetic_dataset(data_dir)

    # Chèn 1 bản ghi từ train sang test để tạo Data Leakage
    train_rows = _read_jsonl(data_dir / "train.jsonl")
    test_rows = _read_jsonl(data_dir / "test.jsonl")
    test_rows.append(dict(train_rows[0], sample_id="leaked_sample"))
    _write_jsonl(data_dir / "test.jsonl", test_rows)

    with pytest.raises(RuntimeError, match="Data Leakage"):
        train_and_evaluate_baselines(
            data_dir=data_dir,
            output_dir=output_dir,
            seed=42,
            models="both",
            min_df=1,
            cv_folds=3,
        )

    assert not (output_dir / "tfidf_logreg" / "model.joblib").exists()
    assert not (output_dir / "baseline_comparison.json").exists()
