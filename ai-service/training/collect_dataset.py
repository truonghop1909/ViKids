"""Script offline thu thập và chuẩn hóa tập dữ liệu ViHSD + bộ mẫu edge-case ViKids.

Script thuộc tầng training/ (tuyệt đối KHÔNG import vào app/ runtime).
Tuân thủ:
- RULE-M02: Ánh xạ nhãn rõ ràng ViHSD 0 (CLEAN) -> CLEAN, 1 (OFFENSIVE) & 2 (HATE) -> TOXIC.
- RULE-M04: Dữ liệu tải về & chuẩn hóa lưu trong ai-service/data/ (đã gitignore).
- Chống training-serving skew: dùng trực tiếp app.pipelines.text.normalizer.normalize_text().
"""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import csv
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
from typing import Any
from urllib.error import URLError
from urllib.request import Request, urlopen
import zipfile

# Bảo đảm chạy trực tiếp bằng `python training/collect_dataset.py` tìm được package `app/`
AI_SERVICE_ROOT = Path(__file__).resolve().parents[1]
if str(AI_SERVICE_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_SERVICE_ROOT))

from app.pipelines.text.lexicon import load_lexicon  # noqa: E402
from app.pipelines.text.normalizer import (  # noqa: E402
    compute_normalized_text_hash,
    normalize_text,
    strip_vietnamese_accents,
)

DEFAULT_RAW_VIHSD_DIR = AI_SERVICE_ROOT / "data" / "raw" / "vihsd"
DEFAULT_OUTPUT_DIR = AI_SERVICE_ROOT / "data" / "standardized"
DEFAULT_CURATED_PATH = AI_SERVICE_ROOT / "training" / "curated_vi_edge_cases.jsonl"

# Nguồn công khai chính thức của tác giả ViHSD (sonlam1102/vihsd & uitnlp/vihsd)
VIHSD_OFFICIAL_ZIP_URLS: tuple[str, ...] = (
    "https://raw.githubusercontent.com/sonlam1102/vihsd/main/data/vihsd.zip",
    "https://raw.githubusercontent.com/sonlam1102/vihsd/master/data/vihsd.zip",
)
VIHSD_PUBLIC_CSV_BASES: tuple[str, ...] = (
    "https://huggingface.co/datasets/sonlam1102/vihsd/resolve/main",
    "https://huggingface.co/datasets/uitnlp/vihsd/resolve/main",
)

# Ánh xạ nhãn chuẩn theo RULE-M02
LABEL_MAPPING_SPEC: dict[str, dict[str, str]] = {
    "0": {"original_label": "CLEAN", "label": "CLEAN"},
    "1": {"original_label": "OFFENSIVE", "label": "TOXIC"},
    "2": {"original_label": "HATE", "label": "TOXIC"},
}

_LABEL_LOOKUP: dict[str, tuple[str, str]] = {
    "0": ("CLEAN", "CLEAN"),
    "0.0": ("CLEAN", "CLEAN"),
    "clean": ("CLEAN", "CLEAN"),
    "1": ("TOXIC", "OFFENSIVE"),
    "1.0": ("TOXIC", "OFFENSIVE"),
    "offensive": ("TOXIC", "OFFENSIVE"),
    "2": ("TOXIC", "HATE"),
    "2.0": ("TOXIC", "HATE"),
    "hate": ("TOXIC", "HATE"),
}

_SPLIT_FILE_CANDIDATES: dict[str, tuple[str, ...]] = {
    "train": ("train.csv", "vihsd_train.csv", "train.jsonl"),
    "dev": ("dev.csv", "val.csv", "validation.csv", "vihsd_dev.csv", "dev.jsonl"),
    "test": ("test.csv", "vihsd_test.csv", "test.jsonl"),
}

_NAN_LITERALS = frozenset({"nan", "none", "null", "n/a", "na"})
_ASCII_WORD_RE = re.compile(r"[a-z]{2,}", re.IGNORECASE)


@dataclass
class DropCounters:
    empty_or_nan_text: int = 0
    invalid_label: int = 0

    @property
    def total(self) -> int:
        return self.empty_or_nan_text + self.invalid_label


def map_label(raw_label: Any) -> tuple[str, str] | None:
    """Ánh xạ nhãn thô (0/1/2 hoặc CLEAN/OFFENSIVE/HATE) sang (label, original_label)."""
    if raw_label is None:
        return None
    key = str(raw_label).strip().lower()
    return _LABEL_LOOKUP.get(key)


def _is_empty_or_nan_text(raw_text: Any) -> bool:
    if raw_text is None:
        return True
    text = str(raw_text).strip()
    if not text:
        return True
    return text.lower() in _NAN_LITERALS


def _detect_auto_slice_tags(
    raw_text: str,
    normalized_text: str,
    has_teencode: bool,
    has_obfuscation: bool,
) -> list[str]:
    tags: list[str] = []
    if has_teencode:
        tags.append("teencode")
    if has_obfuscation:
        tags.append("obfuscation")

    # Gắn thẻ no_diacritics khi câu dài >= 3 từ tiếng Việt/ASCII nhưng hoàn toàn không dấu
    if raw_text and raw_text == strip_vietnamese_accents(raw_text):
        ascii_words = _ASCII_WORD_RE.findall(normalized_text)
        if len(ascii_words) >= 3:
            tags.append("no_diacritics")
    return tags


def _extract_text_and_label(row: dict[str, Any]) -> tuple[Any, Any]:
    text_val = None
    for col in ("free_text", "text", "comment", "content", "raw_text"):
        if col in row and row[col] is not None:
            text_val = row[col]
            break

    label_val = None
    for col in ("label_id", "original_label", "label"):
        if col in row and row[col] is not None and str(row[col]).strip() != "":
            label_val = row[col]
            break
    return text_val, label_val


def _iter_table_rows(file_path: Path) -> list[dict[str, Any]]:
    suffix = file_path.suffix.lower()
    if suffix == ".jsonl":
        rows: list[dict[str, Any]] = []
        with file_path.open("r", encoding="utf-8-sig") as fh:
            for line in fh:
                stripped = line.strip()
                if not stripped:
                    continue
                rows.append(json.loads(stripped))
        return rows

    if suffix == ".csv":
        with file_path.open("r", encoding="utf-8-sig", newline="") as fh:
            reader = csv.DictReader(fh)
            return list(reader)

    raise ValueError(f"Định dạng tệp không được hỗ trợ: {file_path}")


def _find_split_file(vihsd_dir: Path, split: str) -> Path | None:
    for candidate in _SPLIT_FILE_CANDIDATES[split]:
        path = vihsd_dir / candidate
        if path.is_file():
            return path
    return None


def _download_vihsd_via_hf_datasets(raw_dir: Path) -> bool:
    """Ưu tiên tải ViHSD bằng HuggingFace `datasets` nếu thư viện đã được cài."""
    try:
        from datasets import load_dataset  # type: ignore[import-not-found]
    except ImportError:
        return False

    hf_token = os.environ.get("HF_TOKEN") or os.environ.get("HUGGINGFACE_HUB_TOKEN")
    ds_dict = None
    for repo_id in ("sonlam1102/vihsd", "uitnlp/vihsd"):
        try:
            ds_dict = load_dataset(repo_id, token=hf_token)
            break
        except Exception:
            continue
    if ds_dict is None:
        return False

    raw_dir.mkdir(parents=True, exist_ok=True)
    split_map = {"train": "train", "validation": "dev", "dev": "dev", "test": "test"}

    written = 0
    for hf_split, target_name in split_map.items():
        if hf_split not in ds_dict:
            continue
        target_csv = raw_dir / f"{target_name}.csv"
        split_ds = ds_dict[hf_split]
        with target_csv.open("w", encoding="utf-8", newline="") as fh:
            writer = csv.DictWriter(fh, fieldnames=["free_text", "label_id"])
            writer.writeheader()
            for item in split_ds:
                text_val, label_val = _extract_text_and_label(dict(item))
                writer.writerow(
                    {
                        "free_text": "" if text_val is None else str(text_val),
                        "label_id": "" if label_val is None else str(label_val),
                    }
                )
        written += 1

    return written >= 1


def _download_vihsd_official_zip(raw_dir: Path, timeout_seconds: int = 60) -> bool:
    """Tải trực tiếp tệp vihsd.zip chính thức từ repo tác giả sonlam1102/vihsd."""
    raw_dir.mkdir(parents=True, exist_ok=True)
    wanted_names = {"train.csv", "dev.csv", "test.csv"}
    for zip_url in VIHSD_OFFICIAL_ZIP_URLS:
        try:
            req = Request(zip_url, headers={"User-Agent": "ViKids-DatasetCollector/1.0"})
            with urlopen(req, timeout=timeout_seconds) as resp:
                if getattr(resp, "status", 200) != 200:
                    continue
                payload = resp.read()
            if not payload:
                continue

            extracted: set[str] = set()
            with zipfile.ZipFile(io.BytesIO(payload)) as zf:
                for member in zf.infolist():
                    if member.is_dir():
                        continue
                    # Chỉ lấy tên tệp cơ sở an toàn (tránh path traversal / __MACOSX)
                    if "__MACOSX" in member.filename:
                        continue
                    base_name = Path(member.filename).name.lower()
                    if base_name in wanted_names:
                        target_path = raw_dir / base_name
                        target_path.write_bytes(zf.read(member))
                        extracted.add(base_name)
            if extracted == wanted_names:
                return True
        except (URLError, TimeoutError, OSError, zipfile.BadZipFile):
            continue
    return False


def _download_vihsd_direct_csv(raw_dir: Path, timeout_seconds: int = 30) -> bool:
    """Fallback tải trực tiếp các tệp CSV từ HuggingFace (dùng HF_TOKEN nếu có)."""
    raw_dir.mkdir(parents=True, exist_ok=True)
    headers = {"User-Agent": "ViKids-DatasetCollector/1.0"}
    hf_token = os.environ.get("HF_TOKEN") or os.environ.get("HUGGINGFACE_HUB_TOKEN")
    if hf_token:
        headers["Authorization"] = f"Bearer {hf_token}"

    for base_url in VIHSD_PUBLIC_CSV_BASES:
        downloaded_all = True
        for split in ("train", "dev", "test"):
            url = f"{base_url}/{split}.csv"
            target_file = raw_dir / f"{split}.csv"
            try:
                req = Request(url, headers=headers)
                with urlopen(req, timeout=timeout_seconds) as resp:
                    if getattr(resp, "status", 200) != 200:
                        downloaded_all = False
                        break
                    content = resp.read()
                if not content.strip():
                    downloaded_all = False
                    break
                target_file.write_bytes(content)
            except (URLError, TimeoutError, OSError):
                downloaded_all = False
                break
        if downloaded_all:
            return True
    return False


def _compute_file_sha256(file_path: Path) -> str:
    """Tính mã băm SHA-256 của tệp đầu vào phục vụ truy vết tính tái lập dữ liệu."""
    hasher = hashlib.sha256()
    with file_path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def ensure_vihsd_raw_files(
    raw_dir: Path, force_download: bool = False
) -> tuple[Path, str]:
    """Đảm bảo các tệp ViHSD thô tồn tại tại `raw_dir` và trả về (raw_dir, source_mode)."""
    has_existing = all(_find_split_file(raw_dir, s) is not None for s in ("train", "dev", "test"))
    if has_existing and not force_download:
        return raw_dir, "local"

    if _download_vihsd_via_hf_datasets(raw_dir):
        return raw_dir, "hf_datasets"
    if _download_vihsd_official_zip(raw_dir):
        return raw_dir, "official_zip"
    if _download_vihsd_direct_csv(raw_dir):
        return raw_dir, "direct_csv"

    raise RuntimeError(
        "Không thể tải tự động tập ViHSD từ HuggingFace/GitHub. "
        "Hãy kiểm tra kết nối mạng, đặt biến môi trường `HF_TOKEN` hoặc "
        "truyền `--vihsd-dir <thư_mục_csv_cục_bộ>`."
    )


def _standardize_record(
    *,
    sample_id: str,
    source: str,
    raw_text: Any,
    raw_label: Any,
    explicit_slice_tags: list[str] | None,
    drops: DropCounters,
) -> dict[str, Any] | None:
    if _is_empty_or_nan_text(raw_text):
        drops.empty_or_nan_text += 1
        return None

    mapped = map_label(raw_label)
    if mapped is None:
        drops.invalid_label += 1
        return None

    label, original_label = mapped
    raw_str = str(raw_text).strip()
    norm = normalize_text(raw_str)
    if not norm.normalized_text:
        drops.empty_or_nan_text += 1
        return None

    auto_tags = _detect_auto_slice_tags(
        raw_text=raw_str,
        normalized_text=norm.normalized_text,
        has_teencode=norm.has_teencode,
        has_obfuscation=norm.has_obfuscation,
    )
    merged_tags = sorted(
        {
            *(str(t).strip() for t in (explicit_slice_tags or []) if str(t).strip()),
            *auto_tags,
        }
    )

    return {
        "sample_id": sample_id,
        "source": source,
        "raw_text": raw_str,
        "normalized_text": norm.normalized_text,
        "label": label,
        "original_label": original_label,
        "slice_tags": merged_tags,
        "text_hash": compute_normalized_text_hash(norm),
    }


def _load_curated_records(curated_path: Path, drops: DropCounters) -> list[dict[str, Any]]:
    if not curated_path.is_file():
        raise FileNotFoundError(f"Không tìm thấy bộ mẫu bổ sung tại: {curated_path}")

    records: list[dict[str, Any]] = []
    for idx, row in enumerate(_iter_table_rows(curated_path), start=1):
        sample_id = str(row.get("sample_id") or f"vikids_curated_{idx:04d}")
        raw_text = row.get("text") if "text" in row else row.get("raw_text")
        raw_label = row.get("original_label") or row.get("label")
        explicit_tags = row.get("slice_tags")
        tag_list = explicit_tags if isinstance(explicit_tags, list) else []

        standardized = _standardize_record(
            sample_id=sample_id,
            source="vikids_curated",
            raw_text=raw_text,
            raw_label=raw_label,
            explicit_slice_tags=tag_list,
            drops=drops,
        )
        if standardized is not None:
            records.append(standardized)
    return records


def _load_vihsd_records(
    vihsd_dir: Path, drops: DropCounters
) -> tuple[list[dict[str, Any]], dict[str, str]]:
    if not vihsd_dir.is_dir():
        raise FileNotFoundError(f"Không tìm thấy thư mục ViHSD tại: {vihsd_dir}")

    records: list[dict[str, Any]] = []
    raw_file_sha256: dict[str, str] = {}
    found_any_split = False
    for split in ("train", "dev", "test"):
        split_file = _find_split_file(vihsd_dir, split)
        if split_file is None:
            continue
        found_any_split = True
        raw_file_sha256[split] = _compute_file_sha256(split_file)
        source_name = f"vihsd_{split}"
        for idx, row in enumerate(_iter_table_rows(split_file), start=1):
            raw_text, raw_label = _extract_text_and_label(row)
            standardized = _standardize_record(
                sample_id=f"{source_name}_{idx:06d}",
                source=source_name,
                raw_text=raw_text,
                raw_label=raw_label,
                explicit_slice_tags=None,
                drops=drops,
            )
            if standardized is not None:
                records.append(standardized)

    if not found_any_split:
        raise FileNotFoundError(
            f"Thư mục '{vihsd_dir}' không chứa tệp split ViHSD nào (train/dev/test .csv/.jsonl)"
        )
    return records, raw_file_sha256


def build_dataset_summary(
    records: list[dict[str, Any]],
    drops: DropCounters,
    lexicon_version: str,
    *,
    vihsd_source_mode: str = "none",
    raw_file_sha256: dict[str, str] | None = None,
) -> dict[str, Any]:
    """Tính thống kê phân bố nhãn, nguồn, slice_tags và trùng lặp text_hash (chống leakage)."""
    by_source: dict[str, dict[str, int]] = {}
    label_counts: Counter[str] = Counter()
    orig_label_counts: Counter[str] = Counter()
    slice_tag_counts: Counter[str] = Counter()

    hash_counts: Counter[str] = Counter()
    hash_sources: dict[str, set[str]] = defaultdict(set)
    hash_labels: dict[str, set[str]] = defaultdict(set)

    for rec in records:
        src = rec["source"]
        lbl = rec["label"]
        orig_lbl = rec["original_label"]
        thash = rec["text_hash"]

        if src not in by_source:
            by_source[src] = {"total": 0, "CLEAN": 0, "TOXIC": 0}
        by_source[src]["total"] += 1
        by_source[src][lbl] += 1

        label_counts[lbl] += 1
        orig_label_counts[orig_lbl] += 1
        for tag in rec["slice_tags"]:
            slice_tag_counts[tag] += 1

        hash_counts[thash] += 1
        hash_sources[thash].add(src)
        hash_labels[thash].add(lbl)

    total = len(records)
    unique_hashes = len(hash_counts)
    duplicate_hash_groups = sum(1 for c in hash_counts.values() if c > 1)
    cross_source_duplicates = sum(1 for srcs in hash_sources.values() if len(srcs) > 1)
    label_conflict_hashes = sum(1 for lbls in hash_labels.values() if len(lbls) > 1)
    toxic_ratio = round(label_counts["TOXIC"] / total, 4) if total else 0.0

    return {
        "schema_version": "1.0",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "lexicon_version": lexicon_version,
        "vihsd_source_mode": vihsd_source_mode,
        "raw_file_sha256": dict(raw_file_sha256 or {}),
        "label_mapping": LABEL_MAPPING_SPEC,
        "total_records": total,
        "dropped_rows": {
            "empty_or_nan_text": drops.empty_or_nan_text,
            "invalid_label": drops.invalid_label,
            "total": drops.total,
        },
        "by_source": by_source,
        "by_label": {
            "CLEAN": label_counts["CLEAN"],
            "TOXIC": label_counts["TOXIC"],
            "toxic_ratio": toxic_ratio,
        },
        "by_original_label": {
            "CLEAN": orig_label_counts["CLEAN"],
            "OFFENSIVE": orig_label_counts["OFFENSIVE"],
            "HATE": orig_label_counts["HATE"],
        },
        "by_slice_tag": dict(sorted(slice_tag_counts.items())),
        "duplicate_text_hash_stats": {
            "unique_text_hashes": unique_hashes,
            "duplicate_record_count": total - unique_hashes,
            "duplicate_hash_groups": duplicate_hash_groups,
            "cross_source_duplicate_hashes": cross_source_duplicates,
            "label_conflict_hashes": label_conflict_hashes,
        },
    }


def collect_and_standardize_dataset(
    *,
    vihsd_dir: Path | None = None,
    raw_vihsd_dir: Path = DEFAULT_RAW_VIHSD_DIR,
    curated_path: Path | None = DEFAULT_CURATED_PATH,
    output_dir: Path = DEFAULT_OUTPUT_DIR,
    include_vihsd: bool = True,
    force_download: bool = False,
) -> dict[str, Any]:
    """Chạy toàn bộ pipeline thu thập, chuẩn hóa và xuất JSONL + dataset_summary.json."""
    drops = DropCounters()
    records: list[dict[str, Any]] = []
    vihsd_source_mode = "none"
    raw_file_sha256: dict[str, str] = {}

    if include_vihsd:
        if vihsd_dir is not None:
            source_vihsd_dir = vihsd_dir
            vihsd_source_mode = "local"
        else:
            source_vihsd_dir, vihsd_source_mode = ensure_vihsd_raw_files(
                raw_vihsd_dir, force_download=force_download
            )
        vihsd_records, raw_file_sha256 = _load_vihsd_records(source_vihsd_dir, drops)
        records.extend(vihsd_records)

    if curated_path is not None:
        records.extend(_load_curated_records(curated_path, drops))

    output_dir.mkdir(parents=True, exist_ok=True)
    dataset_path = output_dir / "vikids_text_dataset.jsonl"
    summary_path = output_dir / "dataset_summary.json"

    with dataset_path.open("w", encoding="utf-8", newline="\n") as fh:
        for rec in records:
            fh.write(json.dumps(rec, ensure_ascii=False) + "\n")

    lexicon_version = load_lexicon().lexicon_version
    summary = build_dataset_summary(
        records,
        drops,
        lexicon_version=lexicon_version,
        vihsd_source_mode=vihsd_source_mode,
        raw_file_sha256=raw_file_sha256,
    )
    summary_path.write_text(
        json.dumps(summary, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return summary


def _parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Thu thập và chuẩn hóa tập dữ liệu ViHSD + bộ mẫu bổ sung cho ViKids."
    )
    parser.add_argument(
        "--vihsd-dir",
        type=Path,
        default=None,
        help="Đường dẫn thư mục chứa train/dev/test (.csv/.jsonl) ViHSD cục bộ (chế độ offline).",
    )
    parser.add_argument(
        "--raw-vihsd-dir",
        type=Path,
        default=DEFAULT_RAW_VIHSD_DIR,
        help="Thư mục lưu bản thô ViHSD tải tự động (mặc định: ai-service/data/raw/vihsd).",
    )
    parser.add_argument(
        "--curated-path",
        type=Path,
        default=DEFAULT_CURATED_PATH,
        help="Đường dẫn tệp bộ mẫu bổ sung curated_vi_edge_cases.jsonl.",
    )
    parser.add_argument(
        "--no-curated",
        action="store_true",
        help="Bỏ qua bộ mẫu bổ sung curated_vi_edge_cases.jsonl.",
    )
    parser.add_argument(
        "--curated-only",
        action="store_true",
        help="Chỉ chuẩn hóa bộ mẫu bổ sung (không tải/đọc ViHSD).",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Thư mục xuất vikids_text_dataset.jsonl và dataset_summary.json.",
    )
    parser.add_argument(
        "--force-download",
        action="store_true",
        help="Bắt buộc tải lại ViHSD kể cả khi đã có bản thô cục bộ.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = _parse_args(argv)
    curated_path = None if args.no_curated else args.curated_path
    summary = collect_and_standardize_dataset(
        vihsd_dir=args.vihsd_dir,
        raw_vihsd_dir=args.raw_vihsd_dir,
        curated_path=curated_path,
        output_dir=args.output_dir,
        include_vihsd=not args.curated_only,
        force_download=args.force_download,
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
