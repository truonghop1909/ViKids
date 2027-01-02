"""Script offline tiền xử lý, khử trùng và chia tập train/val/test chống Data Leakage.

Script thuộc tầng training/ (tuyệt đối KHÔNG import vào app/ runtime) và chỉ dùng
Python stdlib để chạy mượt trong CI nhẹ không cần `requirements-train.txt`.

Tuân thủ:
- RULE-M01: Chống Data Leakage cứng theo `text_hash`, `raw_text` và nhóm hội thoại/bài đăng
  (`group_id` / `conversation_id` / `post_id`), cố định `seed = 42`.
- RULE-M02: Ánh xạ nhãn tường minh `CLEAN -> 0`, `TOXIC -> 1` (ViHSD: `0 -> CLEAN`,
  `1 (OFFENSIVE) & 2 (HATE) -> TOXIC`).
- RULE-M04: Dữ liệu đầu ra ghi vào `ai-service/data/processed/` (đã nằm trong `.gitignore`).
"""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import random
import sys
from typing import Any

# Bảo đảm chạy trực tiếp bằng `python training/preprocess_dataset.py` tìm được package `app/`
AI_SERVICE_ROOT = Path(__file__).resolve().parents[1]
if str(AI_SERVICE_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_SERVICE_ROOT))

from app.pipelines.text.normalizer import (  # noqa: E402
    compute_normalized_text_hash,
    normalize_text,
)

DEFAULT_INPUT_PATH = AI_SERVICE_ROOT / "data" / "standardized" / "vikids_text_dataset.jsonl"
DEFAULT_OUTPUT_DIR = AI_SERVICE_ROOT / "data" / "processed"
DEFAULT_SEED = 42

# Ánh xạ nhãn chuẩn theo RULE-M02
LABEL_TO_ID: dict[str, int] = {"CLEAN": 0, "TOXIC": 1}
ID_TO_LABEL: dict[int, str] = {0: "CLEAN", 1: "TOXIC"}
LABEL_MAPPING_SPEC: dict[str, dict[str, Any]] = {
    "0": {"original_label": "CLEAN", "label": "CLEAN", "label_id": 0},
    "1": {"original_label": "OFFENSIVE", "label": "TOXIC", "label_id": 1},
    "2": {"original_label": "HATE", "label": "TOXIC", "label_id": 1},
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
    "toxic": ("TOXIC", "OFFENSIVE"),
}

_VIHSD_SOURCE_TO_SPLIT: dict[str, str] = {
    "vihsd_train": "train",
    "vihsd_dev": "val",
    "vihsd_test": "test",
}

_OVERLAP_PRIORITY_ORDERS: dict[str, tuple[str, str, str]] = {
    "test_val_train": ("test", "val", "train"),
    "train_val_test": ("train", "val", "test"),
}

_SPLIT_NAMES: tuple[str, str, str] = ("train", "val", "test")
_SPLIT_SEED_OFFSETS: dict[str, int] = {"train": 101, "val": 202, "test": 303}

# Thứ tự ưu tiên chọn primary_slice_tag (từ thẻ ngữ cảnh hiếm đến phổ biến) để phân tầng
PRIMARY_SLICE_PRIORITY: tuple[str, ...] = (
    "sarcasm",
    "quote_or_defense",
    "negation",
    "benign_lookalike",
    "obfuscation",
    "no_diacritics",
    "teencode",
    "slang",
)

REQUIRED_EVAL_SLICES: tuple[str, ...] = (
    "benign_lookalike",
    "negation",
    "no_diacritics",
    "obfuscation",
    "quote_or_defense",
    "sarcasm",
    "slang",
    "teencode",
)

_GROUP_FIELDS: tuple[str, ...] = ("group_id", "conversation_id", "post_id")
_VALID_GROUP_PREFIXES: tuple[str, ...] = tuple(f"{f}:" for f in _GROUP_FIELDS)
_NAN_LITERALS = frozenset({"nan", "none", "null", "n/a", "na"})


@dataclass
class _ParsedRecord:
    sample_id: str
    source: str
    raw_text: str
    normalized_text: str
    label: str
    original_label: str
    slice_tags: list[str]
    text_hash: str
    explicit_group_ids: list[str] = field(default_factory=list)


@dataclass
class _MergedHashItem:
    text_hash: str
    normalized_text: str
    label: str
    original_label: str
    slice_tags: list[str]
    sources_in_group: list[str]
    explicit_group_ids: list[str]
    records: list[_ParsedRecord] = field(default_factory=list)


@dataclass
class _Cluster:
    cluster_id: str
    items: list[_MergedHashItem]
    sources: set[str]
    cluster_label: str
    primary_slice_tag: str
    is_curated_only: bool

    @property
    def size(self) -> int:
        return len(self.items)


class _UnionFind:
    """Cấu trúc Union-Find gom nhóm liên thông để tránh tách nhóm hoặc văn bản qua 2 split."""

    def __init__(self, n: int) -> None:
        self._parent = list(range(n))
        self._rank = [0] * n

    def find(self, x: int) -> int:
        root = x
        while self._parent[root] != root:
            root = self._parent[root]
        while self._parent[x] != root:
            nxt = self._parent[x]
            self._parent[x] = root
            x = nxt
        return root

    def union(self, a: int, b: int) -> None:
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return
        if self._rank[ra] < self._rank[rb]:
            ra, rb = rb, ra
        self._parent[rb] = ra
        if self._rank[ra] == self._rank[rb]:
            self._rank[ra] += 1


def _compute_file_sha256(file_path: Path) -> str:
    hasher = hashlib.sha256()
    with file_path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def _validate_ratios(train_ratio: float, val_ratio: float, test_ratio: float, name: str) -> None:
    for split_name, val in (
        ("train", train_ratio),
        ("val", val_ratio),
        ("test", test_ratio),
    ):
        if val <= 0.0 or val >= 1.0:
            raise ValueError(
                f"Tỷ lệ {name}.{split_name} phải nằm trong khoảng (0, 1), nhận được: {val}"
            )
    total = train_ratio + val_ratio + test_ratio
    if abs(total - 1.0) > 1e-6:
        raise ValueError(
            f"Tổng tỷ lệ {name} (train + val + test) phải bằng 1.0, nhận được: {total:.6f}"
        )


def _is_empty_or_nan(val: Any) -> bool:
    if val is None:
        return True
    s = str(val).strip()
    return not s or s.lower() in _NAN_LITERALS


def _resolve_record_label(row: dict[str, Any]) -> tuple[str, str] | None:
    """Ánh xạ nhãn fail-closed theo RULE-M02 trên tất cả các trường nhãn hiện diện."""
    mapped_by_field: dict[str, tuple[str, str]] = {}

    for field_name in ("original_label", "label", "label_id"):
        raw_val = row.get(field_name)
        if _is_empty_or_nan(raw_val):
            continue
        mapped = _LABEL_LOOKUP.get(str(raw_val).strip().lower())
        if mapped is None:
            return None
        mapped_by_field[field_name] = mapped

    if not mapped_by_field:
        return None

    binary_labels = {val[0] for val in mapped_by_field.values()}
    if len(binary_labels) > 1:
        return None

    binary_label = next(iter(binary_labels))
    if binary_label == "CLEAN":
        return "CLEAN", "CLEAN"

    # Ưu tiên original_label để phân biệt rõ OFFENSIVE vs HATE trong nhóm TOXIC
    if "original_label" in mapped_by_field:
        return "TOXIC", mapped_by_field["original_label"][1]
    if any(val[1] == "HATE" for val in mapped_by_field.values()):
        return "TOXIC", "HATE"
    return "TOXIC", "OFFENSIVE"


def _normalize_group_key(field_name: str, raw_value: Any) -> str | None:
    """Chuẩn hóa khóa nhóm theo dạng `<field>:<value>`, không gắn trùng tiền tố hợp lệ."""
    if _is_empty_or_nan(raw_value):
        return None
    val_str = str(raw_value).strip()
    for prefix in _VALID_GROUP_PREFIXES:
        if val_str.startswith(prefix):
            suffix = val_str[len(prefix) :].strip()
            return f"{prefix}{suffix}" if suffix else None
    return f"{field_name}:{val_str}"


def _extract_explicit_group_ids(row: dict[str, Any]) -> list[str]:
    """Trích xuất toàn bộ khóa nhóm hợp lệ trên 1 bản ghi (đồng bộ cho đọc & kiểm định)."""
    group_keys: set[str] = set()
    for field_name in _GROUP_FIELDS:
        norm_key = _normalize_group_key(field_name, row.get(field_name))
        if norm_key is not None:
            group_keys.add(norm_key)

    raw_group_ids = row.get("group_ids")
    if isinstance(raw_group_ids, list):
        for raw_val in raw_group_ids:
            norm_key = _normalize_group_key("group_id", raw_val)
            if norm_key is not None:
                group_keys.add(norm_key)

    return sorted(group_keys)


def _select_primary_slice_tag(tags: set[str] | list[str]) -> str:
    tag_set = set(tags)
    for candidate in PRIMARY_SLICE_PRIORITY:
        if candidate in tag_set:
            return candidate
    if tag_set:
        return sorted(tag_set)[0]
    return "none"


def _load_input_records(input_path: Path) -> tuple[list[_ParsedRecord], int, int]:
    """Đọc tệp JSONL đầu vào, luôn chuẩn hóa lại từ raw_text/text_hash và lọc bản ghi lỗi."""
    if not input_path.is_file():
        raise FileNotFoundError(f"Không tìm thấy tệp dữ liệu đầu vào tại: {input_path}")

    parsed: list[_ParsedRecord] = []
    input_total = 0
    dropped_invalid = 0

    with input_path.open("r", encoding="utf-8-sig") as fh:
        for line in fh:
            stripped = line.strip()
            if not stripped:
                continue
            input_total += 1
            row = json.loads(stripped)
            if not isinstance(row, dict):
                dropped_invalid += 1
                continue

            raw_val = row.get("raw_text") if "raw_text" in row else row.get("text")
            if _is_empty_or_nan(raw_val):
                dropped_invalid += 1
                continue
            raw_text = str(raw_val).strip()

            mapped = _resolve_record_label(row)
            if mapped is None:
                dropped_invalid += 1
                continue
            label, original_label = mapped

            # Luôn chuẩn hóa lại từ raw_text để đồng nhất 100% Training–Serving
            # và chống rò rỉ khi JSONL đầu vào chứa normalized_text cũ (RULE-M01)
            norm_res = normalize_text(raw_text)
            normalized_text = norm_res.normalized_text
            if not normalized_text:
                dropped_invalid += 1
                continue
            text_hash = compute_normalized_text_hash(norm_res)

            sample_id = (
                str(row.get("sample_id")).strip()
                if not _is_empty_or_nan(row.get("sample_id"))
                else f"sample_{text_hash[:12]}"
            )
            source = (
                str(row.get("source")).strip()
                if not _is_empty_or_nan(row.get("source"))
                else "unknown"
            )
            raw_tags = row.get("slice_tags")
            slice_tags = (
                sorted({str(t).strip() for t in raw_tags if not _is_empty_or_nan(t)})
                if isinstance(raw_tags, list)
                else []
            )

            parsed.append(
                _ParsedRecord(
                    sample_id=sample_id,
                    source=source,
                    raw_text=raw_text,
                    normalized_text=normalized_text,
                    label=label,
                    original_label=original_label,
                    slice_tags=slice_tags,
                    text_hash=text_hash,
                    explicit_group_ids=_extract_explicit_group_ids(row),
                )
            )

    return parsed, input_total, dropped_invalid


def _deduplicate_by_text_hash(
    records: list[_ParsedRecord],
    conflict_policy: str,
) -> tuple[list[_MergedHashItem], dict[str, int]]:
    """Khử trùng theo `text_hash`, gộp `slice_tags` và xử lý xung đột nhãn CLEAN/TOXIC."""
    grouped: dict[str, list[_ParsedRecord]] = defaultdict(list)
    for rec in records:
        grouped[rec.text_hash].append(rec)

    merged_items: list[_MergedHashItem] = []
    stats: dict[str, int] = {
        "unique_text_hashes_before_conflict_filter": len(grouped),
        "duplicate_hash_groups": 0,
        "exact_or_normalized_duplicates_merged": 0,
        "cross_source_duplicate_hashes_detected": 0,
        "label_conflict_hashes_detected": 0,
        "label_conflict_records_detected": 0,
        "label_conflict_hashes_dropped": 0,
        "label_conflict_records_dropped": 0,
    }

    # Duyệt theo thứ tự text_hash đã sắp xếp để bảo đảm tất định 100%
    for text_hash in sorted(grouped):
        group = sorted(grouped[text_hash], key=lambda r: (r.sample_id, r.source, r.raw_text))
        if len(group) > 1:
            stats["duplicate_hash_groups"] += 1

        sources_in_group = sorted({r.source for r in group})
        if len(sources_in_group) > 1:
            stats["cross_source_duplicate_hashes_detected"] += 1

        label_counts = Counter(r.label for r in group)
        resolved_label: str

        if len(label_counts) > 1:
            stats["label_conflict_hashes_detected"] += 1
            stats["label_conflict_records_detected"] += len(group)

            if conflict_policy == "drop":
                stats["label_conflict_hashes_dropped"] += 1
                stats["label_conflict_records_dropped"] += len(group)
                continue
            elif conflict_policy == "majority":
                clean_cnt = label_counts["CLEAN"]
                toxic_cnt = label_counts["TOXIC"]
                if clean_cnt == toxic_cnt:
                    stats["label_conflict_hashes_dropped"] += 1
                    stats["label_conflict_records_dropped"] += len(group)
                    continue
                resolved_label = "TOXIC" if toxic_cnt > clean_cnt else "CLEAN"
            elif conflict_policy == "prefer_toxic":
                resolved_label = "TOXIC"
            else:
                raise ValueError(f"Chính sách conflict_policy không hợp lệ: {conflict_policy}")
        else:
            resolved_label = group[0].label

        stats["exact_or_normalized_duplicates_merged"] += len(group) - 1

        # Chọn original_label nghiêm trọng nhất trong các bản ghi cùng nhãn đã chốt
        if resolved_label == "CLEAN":
            resolved_orig = "CLEAN"
        else:
            orig_labels = {r.original_label for r in group if r.label == "TOXIC"}
            resolved_orig = "HATE" if "HATE" in orig_labels else "OFFENSIVE"

        merged_tags = sorted({tag for r in group for tag in r.slice_tags})
        explicit_groups = sorted(
            {gid for r in group for gid in r.explicit_group_ids}
        )

        merged_items.append(
            _MergedHashItem(
                text_hash=text_hash,
                normalized_text=group[0].normalized_text,
                label=resolved_label,
                original_label=resolved_orig,
                slice_tags=merged_tags,
                sources_in_group=sources_in_group,
                explicit_group_ids=explicit_groups,
                records=group,
            )
        )

    return merged_items, stats


def _build_clusters(items: list[_MergedHashItem]) -> list[_Cluster]:
    """Gom nhóm liên thông theo `group_id`/`conversation_id`/`post_id` và `raw_text.strip()`."""
    n = len(items)
    uf = _UnionFind(n)

    group_key_owner: dict[str, int] = {}
    raw_text_owner: dict[str, int] = {}

    for idx, item in enumerate(items):
        for gkey in item.explicit_group_ids:
            if gkey in group_key_owner:
                uf.union(idx, group_key_owner[gkey])
            else:
                group_key_owner[gkey] = idx

        # Đối chiếu thêm trùng lặp raw_text sau strip để khóa chặt rò rỉ 2 tầng
        for rec in item.records:
            raw_key = rec.raw_text.strip()
            if raw_key in raw_text_owner:
                uf.union(idx, raw_text_owner[raw_key])
            else:
                raw_text_owner[raw_key] = idx

    components: dict[int, list[_MergedHashItem]] = defaultdict(list)
    for idx, item in enumerate(items):
        components[uf.find(idx)].append(item)

    clusters: list[_Cluster] = []
    for comp_items in components.values():
        sorted_items = sorted(comp_items, key=lambda it: it.text_hash)
        cluster_id = sorted_items[0].text_hash
        sources: set[str] = {src for it in sorted_items for src in it.sources_in_group}
        cluster_label = (
            "TOXIC" if any(it.label == "TOXIC" for it in sorted_items) else "CLEAN"
        )
        all_tags = {tag for it in sorted_items for tag in it.slice_tags}
        primary_slice = _select_primary_slice_tag(all_tags)
        is_curated_only = sources == {"vikids_curated"}

        clusters.append(
            _Cluster(
                cluster_id=cluster_id,
                items=sorted_items,
                sources=sources,
                cluster_label=cluster_label,
                primary_slice_tag=primary_slice,
                is_curated_only=is_curated_only,
            )
        )

    clusters.sort(key=lambda c: c.cluster_id)
    return clusters


def _stratified_group_assign(
    clusters: list[_Cluster],
    ratios: dict[str, float],
    rng: random.Random,
) -> dict[str, list[_Cluster]]:
    """Chia phân tầng theo `(cluster_label, primary_slice_tag)` bảo toàn từng cluster."""
    assigned: dict[str, list[_Cluster]] = {s: [] for s in _SPLIT_NAMES}
    if not clusters:
        return assigned

    strata: dict[tuple[str, str], list[_Cluster]] = defaultdict(list)
    for cluster in clusters:
        strata[(cluster.cluster_label, cluster.primary_slice_tag)].append(cluster)

    global_counts: dict[str, int] = {s: 0 for s in _SPLIT_NAMES}
    total_all_items = sum(c.size for c in clusters)
    global_targets = {s: total_all_items * ratios[s] for s in _SPLIT_NAMES}

    for stratum_key in sorted(strata):
        stratum_clusters = sorted(strata[stratum_key], key=lambda c: c.cluster_id)
        rng.shuffle(stratum_clusters)

        stratum_total = sum(c.size for c in stratum_clusters)
        stratum_targets = {s: stratum_total * ratios[s] for s in _SPLIT_NAMES}
        stratum_counts: dict[str, int] = {s: 0 for s in _SPLIT_NAMES}

        # Đảm bảo stratum nhỏ (n >= 3) có tối thiểu 1 cụm ở mỗi split (val/test không bị rỗng)
        if len(stratum_clusters) >= 3:
            for split_name, cluster in zip(_SPLIT_NAMES, stratum_clusters[:3]):
                assigned[split_name].append(cluster)
                stratum_counts[split_name] += cluster.size
                global_counts[split_name] += cluster.size
            remaining = stratum_clusters[3:]
        else:
            remaining = stratum_clusters

        for cluster in remaining:
            # Ưu tiên split có tỷ lệ thiếu hụt tương đối trong stratum lớn nhất;
            # hòa thì cân bằng theo thiếu hụt toàn cục rồi mới đến thứ tự chuẩn.
            def _priority_key(split_name: str) -> tuple[float, float, int]:
                s_target = max(stratum_targets[split_name], 1e-9)
                g_target = max(global_targets[split_name], 1e-9)
                s_rel_deficit = (
                    stratum_targets[split_name] - stratum_counts[split_name]
                ) / s_target
                g_rel_deficit = (
                    global_targets[split_name] - global_counts[split_name]
                ) / g_target
                tie_order = -_SPLIT_NAMES.index(split_name)
                return (round(s_rel_deficit, 9), round(g_rel_deficit, 9), tie_order)

            chosen_split = max(_SPLIT_NAMES, key=_priority_key)
            assigned[chosen_split].append(cluster)
            stratum_counts[chosen_split] += cluster.size
            global_counts[chosen_split] += cluster.size

    return assigned


def _pick_representative_record(item: _MergedHashItem, assigned_split: str) -> _ParsedRecord:
    """Chọn bản ghi đại diện tất định cho 1 `text_hash` sau khi đã chốt split."""
    matching_vihsd_source = {
        "train": "vihsd_train",
        "val": "vihsd_dev",
        "test": "vihsd_test",
    }[assigned_split]

    def _rank(rec: _ParsedRecord) -> tuple[int, int, str, str, str]:
        # Ưu tiên giữ metadata của vikids_curated nếu trùng, tiếp theo ưu tiên nguồn khớp split
        source_rank = 0 if rec.source == "vikids_curated" else (
            1 if rec.source == matching_vihsd_source else 2
        )
        label_match_rank = 0 if rec.label == item.label else 1
        return (label_match_rank, source_rank, rec.sample_id, rec.source, rec.raw_text)

    return min(item.records, key=_rank)


def verify_no_data_leakage(split_records: dict[str, list[dict[str, Any]]]) -> dict[str, Any]:
    """Tự kiểm định hậu xử lý bắt buộc (RULE-M01): fail-closed nếu phát hiện bất kỳ rò rỉ nào."""
    text_hashes: dict[str, set[str]] = {}
    raw_texts: dict[str, set[str]] = {}
    sample_ids: dict[str, set[str]] = {}
    group_ids: dict[str, set[str]] = {}

    within_split_dup_hashes = 0
    within_split_dup_sample_ids = 0

    for split_name in _SPLIT_NAMES:
        rows = split_records.get(split_name, [])
        h_set: set[str] = set()
        r_set: set[str] = set()
        s_set: set[str] = set()
        g_set: set[str] = set()

        for row in rows:
            th = str(row["text_hash"])
            if th in h_set:
                within_split_dup_hashes += 1
            h_set.add(th)

            sid = str(row["sample_id"])
            if sid in s_set:
                within_split_dup_sample_ids += 1
            s_set.add(sid)

            r_set.add(str(row["raw_text"]).strip())

            g_set.update(_extract_explicit_group_ids(row))

        text_hashes[split_name] = h_set
        raw_texts[split_name] = r_set
        sample_ids[split_name] = s_set
        group_ids[split_name] = g_set

    train_val_overlap = len(text_hashes["train"] & text_hashes["val"])
    train_test_overlap = len(text_hashes["train"] & text_hashes["test"])
    val_test_overlap = len(text_hashes["val"] & text_hashes["test"])

    raw_tv = len(raw_texts["train"] & raw_texts["val"])
    raw_tt = len(raw_texts["train"] & raw_texts["test"])
    raw_vt = len(raw_texts["val"] & raw_texts["test"])

    sample_id_overlap = (
        len(sample_ids["train"] & sample_ids["val"])
        + len(sample_ids["train"] & sample_ids["test"])
        + len(sample_ids["val"] & sample_ids["test"])
    )
    group_id_overlap = (
        len(group_ids["train"] & group_ids["val"])
        + len(group_ids["train"] & group_ids["test"])
        + len(group_ids["val"] & group_ids["test"])
    )

    audit: dict[str, Any] = {
        "train_val_overlap": train_val_overlap,
        "train_test_overlap": train_test_overlap,
        "val_test_overlap": val_test_overlap,
        "raw_text_train_val_overlap": raw_tv,
        "raw_text_train_test_overlap": raw_tt,
        "raw_text_val_test_overlap": raw_vt,
        "sample_id_overlap": sample_id_overlap,
        "group_id_overlap": group_id_overlap,
        "within_split_duplicate_text_hashes": within_split_dup_hashes,
        "within_split_duplicate_sample_ids": within_split_dup_sample_ids,
        "passed": False,
    }

    violations = {k: v for k, v in audit.items() if isinstance(v, int) and v > 0}
    if violations:
        raise RuntimeError(f"Phát hiện Data Leakage trong tập chia (RULE-M01): {violations}")

    audit["passed"] = True
    return audit


def _summarize_split(rows: list[dict[str, Any]], total_output: int) -> dict[str, Any]:
    label_counts: Counter[str] = Counter()
    orig_counts: Counter[str] = Counter()
    source_counts: Counter[str] = Counter()
    slice_counts: Counter[str] = Counter()

    for row in rows:
        label_counts[row["label"]] += 1
        orig_counts[row["original_label"]] += 1
        source_counts[row["source"]] += 1
        for tag in row["slice_tags"]:
            slice_counts[tag] += 1

    count = len(rows)
    return {
        "total": count,
        "ratio_of_total": round(count / total_output, 4) if total_output else 0.0,
        "by_label": {
            "CLEAN": label_counts["CLEAN"],
            "TOXIC": label_counts["TOXIC"],
            "toxic_ratio": round(label_counts["TOXIC"] / count, 4) if count else 0.0,
        },
        "by_original_label": {
            "CLEAN": orig_counts["CLEAN"],
            "OFFENSIVE": orig_counts["OFFENSIVE"],
            "HATE": orig_counts["HATE"],
        },
        "by_source": dict(sorted(source_counts.items())),
        "by_slice_tag": dict(sorted(slice_counts.items())),
    }


def preprocess_dataset(
    *,
    input_path: Path = DEFAULT_INPUT_PATH,
    output_dir: Path = DEFAULT_OUTPUT_DIR,
    seed: int = DEFAULT_SEED,
    train_ratio: float = 0.8,
    val_ratio: float = 0.1,
    test_ratio: float = 0.1,
    curated_train_ratio: float = 0.6,
    curated_val_ratio: float = 0.2,
    curated_test_ratio: float = 0.2,
    resplit_all: bool = False,
    overlap_priority: str = "test_val_train",
    conflict_policy: str = "drop",
) -> dict[str, Any]:
    """Chạy toàn bộ pipeline khử trùng, chia tập chống data leakage và ghi manifest."""
    if overlap_priority not in _OVERLAP_PRIORITY_ORDERS:
        raise ValueError(f"overlap_priority không hợp lệ: {overlap_priority}")
    if conflict_policy not in ("drop", "majority", "prefer_toxic"):
        raise ValueError(f"conflict_policy không hợp lệ: {conflict_policy}")

    _validate_ratios(train_ratio, val_ratio, test_ratio, "resplit")
    _validate_ratios(curated_train_ratio, curated_val_ratio, curated_test_ratio, "curated")

    parsed_records, input_total, dropped_invalid = _load_input_records(input_path)
    if not parsed_records:
        raise ValueError(f"Không có bản ghi hợp lệ nào trong tệp đầu vào: {input_path}")

    merged_items, dedup_stats = _deduplicate_by_text_hash(
        parsed_records, conflict_policy=conflict_policy
    )
    if not merged_items:
        raise ValueError("Không còn bản ghi nào sau khi khử trùng và lọc xung đột nhãn.")

    clusters = _build_clusters(merged_items)
    rng = random.Random(seed)

    resplit_ratios = {"train": train_ratio, "val": val_ratio, "test": test_ratio}
    curated_ratios = {
        "train": curated_train_ratio,
        "val": curated_val_ratio,
        "test": curated_test_ratio,
    }

    split_clusters: dict[str, list[_Cluster]] = {s: [] for s in _SPLIT_NAMES}
    cross_split_clusters_resolved = 0

    if resplit_all:
        split_clusters = _stratified_group_assign(clusters, resplit_ratios, rng)
    else:
        priority_order = _OVERLAP_PRIORITY_ORDERS[overlap_priority]
        curated_clusters: list[_Cluster] = []
        other_clusters: list[_Cluster] = []

        for cluster in clusters:
            vihsd_splits = {
                _VIHSD_SOURCE_TO_SPLIT[src]
                for src in cluster.sources
                if src in _VIHSD_SOURCE_TO_SPLIT
            }
            if vihsd_splits:
                if len(vihsd_splits) > 1 or len(cluster.sources) > 1:
                    cross_split_clusters_resolved += 1
                chosen = next(s for s in priority_order if s in vihsd_splits)
                split_clusters[chosen].append(cluster)
            elif cluster.is_curated_only:
                curated_clusters.append(cluster)
            else:
                other_clusters.append(cluster)

        curated_assigned = _stratified_group_assign(curated_clusters, curated_ratios, rng)
        other_assigned = _stratified_group_assign(other_clusters, resplit_ratios, rng)
        for split_name in _SPLIT_NAMES:
            split_clusters[split_name].extend(curated_assigned[split_name])
            split_clusters[split_name].extend(other_assigned[split_name])

    # Chuyển cụm thành danh sách dòng JSONL chuẩn và bảo đảm sample_id duy nhất toàn cục
    used_sample_ids: set[str] = set()
    split_records: dict[str, list[dict[str, Any]]] = {s: [] for s in _SPLIT_NAMES}

    for split_name in _SPLIT_NAMES:
        rows: list[dict[str, Any]] = []
        for cluster in split_clusters[split_name]:
            for item in cluster.items:
                rep = _pick_representative_record(item, split_name)
                base_sample_id = rep.sample_id
                sample_id = base_sample_id
                suffix = 1
                while sample_id in used_sample_ids:
                    sample_id = (
                        f"{base_sample_id}_{item.text_hash[:8]}"
                        if suffix == 1
                        else f"{base_sample_id}_{item.text_hash[:8]}_{suffix}"
                    )
                    suffix += 1
                used_sample_ids.add(sample_id)

                row_dict: dict[str, Any] = {
                    "sample_id": sample_id,
                    "source": rep.source,
                    "raw_text": rep.raw_text,
                    "normalized_text": item.normalized_text,
                    "label": item.label,
                    "label_id": LABEL_TO_ID[item.label],
                    "original_label": item.original_label,
                    "slice_tags": list(item.slice_tags),
                    "text_hash": item.text_hash,
                    "split": split_name,
                }
                if item.explicit_group_ids:
                    row_dict["group_id"] = item.explicit_group_ids[0]
                    if len(item.explicit_group_ids) > 1:
                        row_dict["group_ids"] = list(item.explicit_group_ids)
                rows.append(row_dict)

        # Sắp xếp tất định rồi xáo trộn bằng seed riêng của từng split (tái lập 100%)
        rows.sort(key=lambda r: (r["sample_id"], r["text_hash"]))
        split_rng = random.Random(seed + _SPLIT_SEED_OFFSETS[split_name])
        split_rng.shuffle(rows)
        split_records[split_name] = rows

    # Tự kiểm định bắt buộc chống Data Leakage trước khi xuất tệp (fail-closed)
    leakage_audit = verify_no_data_leakage(split_records)

    output_dir.mkdir(parents=True, exist_ok=True)
    output_files_sha256: dict[str, str] = {}
    for split_name in _SPLIT_NAMES:
        out_file = output_dir / f"{split_name}.jsonl"
        with out_file.open("w", encoding="utf-8", newline="\n") as fh:
            for row in split_records[split_name]:
                fh.write(json.dumps(row, ensure_ascii=False) + "\n")
        output_files_sha256[split_name] = _compute_file_sha256(out_file)

    total_output = sum(len(split_records[s]) for s in _SPLIT_NAMES)
    splits_summary = {
        split_name: _summarize_split(split_records[split_name], total_output)
        for split_name in _SPLIT_NAMES
    }

    val_tags = set(splits_summary["val"]["by_slice_tag"].keys())
    test_tags = set(splits_summary["test"]["by_slice_tag"].keys())
    missing_in_val = sorted(t for t in REQUIRED_EVAL_SLICES if t not in val_tags)
    missing_in_test = sorted(t for t in REQUIRED_EVAL_SLICES if t not in test_tags)

    manifest: dict[str, Any] = {
        "schema_version": "1.0",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "seed": seed,
        "mode": "resplit-all" if resplit_all else "preserve-vihsd",
        "overlap_priority": overlap_priority,
        "conflict_policy": conflict_policy,
        "ratios": {
            "resplit": resplit_ratios,
            "curated": curated_ratios,
        },
        "input_file_name": input_path.name,
        "input_file_sha256": _compute_file_sha256(input_path),
        "output_files_sha256": output_files_sha256,
        "label_mapping": {
            "binary_to_id": LABEL_TO_ID,
            "id_to_binary": {str(k): v for k, v in ID_TO_LABEL.items()},
            "vihsd_raw_to_binary": LABEL_MAPPING_SPEC,
        },
        "deduplication_and_filtering": {
            "input_total_records": input_total,
            "dropped_invalid_or_empty": dropped_invalid,
            **dedup_stats,
            "cross_split_clusters_resolved": cross_split_clusters_resolved,
            "total_clusters": len(clusters),
            "output_total_records": total_output,
        },
        "splits": splits_summary,
        "slice_coverage_check": {
            "required_slices": list(REQUIRED_EVAL_SLICES),
            "all_required_slices_in_val": len(missing_in_val) == 0,
            "all_required_slices_in_test": len(missing_in_test) == 0,
            "missing_in_val": missing_in_val,
            "missing_in_test": missing_in_test,
        },
        "leakage_audit": leakage_audit,
    }

    manifest_path = output_dir / "split_manifest.json"
    manifest_path.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return manifest


def _parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "Tiền xử lý, khử trùng theo text_hash và chia tập train/val/test "
            "chống Data Leakage (RULE-M01, seed=42) cho ViKids."
        )
    )
    parser.add_argument(
        "--input",
        type=Path,
        default=DEFAULT_INPUT_PATH,
        help="Đường dẫn tệp vikids_text_dataset.jsonl đầu vào.",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Thư mục xuất train.jsonl, val.jsonl, test.jsonl và split_manifest.json.",
    )
    parser.add_argument(
        "--seed",
        type=int,
        default=DEFAULT_SEED,
        help="Seed cố định để bảo đảm chia tập tái lập 100%% (mặc định: 42).",
    )
    parser.add_argument(
        "--train-ratio",
        type=float,
        default=0.8,
        help="Tỷ lệ train cho chế độ --resplit-all (mặc định: 0.8).",
    )
    parser.add_argument(
        "--val-ratio",
        type=float,
        default=0.1,
        help="Tỷ lệ val cho chế độ --resplit-all (mặc định: 0.1).",
    )
    parser.add_argument(
        "--test-ratio",
        type=float,
        default=0.1,
        help="Tỷ lệ test cho chế độ --resplit-all (mặc định: 0.1).",
    )
    parser.add_argument(
        "--curated-train-ratio",
        type=float,
        default=0.6,
        help="Tỷ lệ train cho nguồn vikids_curated ở chế độ mặc định (mặc định: 0.6).",
    )
    parser.add_argument(
        "--curated-val-ratio",
        type=float,
        default=0.2,
        help="Tỷ lệ val cho nguồn vikids_curated ở chế độ mặc định (mặc định: 0.2).",
    )
    parser.add_argument(
        "--curated-test-ratio",
        type=float,
        default=0.2,
        help="Tỷ lệ test cho nguồn vikids_curated ở chế độ mặc định (mặc định: 0.2).",
    )
    parser.add_argument(
        "--resplit-all",
        action="store_true",
        help="Chia lại toàn bộ dữ liệu theo tỷ lệ train/val/test thay vì giữ ranh giới ViHSD.",
    )
    parser.add_argument(
        "--overlap-priority",
        choices=("test_val_train", "train_val_test"),
        default="test_val_train",
        help=(
            "Thứ tự ưu tiên giữ bản ghi trùng chéo nguồn ViHSD "
            "(mặc định: test_val_train để bảo toàn tập đánh giá)."
        ),
    )
    parser.add_argument(
        "--conflict-policy",
        choices=("drop", "majority", "prefer_toxic"),
        default="drop",
        help="Chính sách xử lý xung đột nhãn CLEAN/TOXIC trên cùng text_hash (mặc định: drop).",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = _parse_args(argv)
    manifest = preprocess_dataset(
        input_path=args.input,
        output_dir=args.output_dir,
        seed=args.seed,
        train_ratio=args.train_ratio,
        val_ratio=args.val_ratio,
        test_ratio=args.test_ratio,
        curated_train_ratio=args.curated_train_ratio,
        curated_val_ratio=args.curated_val_ratio,
        curated_test_ratio=args.curated_test_ratio,
        resplit_all=args.resplit_all,
        overlap_priority=args.overlap_priority,
        conflict_policy=args.conflict_policy,
    )
    print(json.dumps(manifest, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
