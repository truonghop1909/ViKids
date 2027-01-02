import csv
import hashlib
import json
from pathlib import Path

import pytest

from app.pipelines.text.normalizer import compute_normalized_text_hash, normalize_text
from training.collect_dataset import (
    DEFAULT_CURATED_PATH,
    _iter_table_rows,
    collect_and_standardize_dataset,
    main,
    map_label,
)


def _write_csv(path: Path, rows: list[tuple[str, str]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as fh:
        writer = csv.writer(fh)
        writer.writerow(["free_text", "label_id"])
        for text, label in rows:
            writer.writerow([text, label])


def _write_jsonl(path: Path, rows: list[dict[str, object]]) -> None:
    with path.open("w", encoding="utf-8", newline="\n") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def test_label_mapping_follows_rule_m02() -> None:
    assert map_label(0) == ("CLEAN", "CLEAN")
    assert map_label("0") == ("CLEAN", "CLEAN")
    assert map_label("CLEAN") == ("CLEAN", "CLEAN")
    assert map_label(1) == ("TOXIC", "OFFENSIVE")
    assert map_label("1") == ("TOXIC", "OFFENSIVE")
    assert map_label("OFFENSIVE") == ("TOXIC", "OFFENSIVE")
    assert map_label(2) == ("TOXIC", "HATE")
    assert map_label("2") == ("TOXIC", "HATE")
    assert map_label("HATE") == ("TOXIC", "HATE")
    assert map_label("99") is None
    assert map_label("") is None
    assert map_label(None) is None


def test_curated_edge_cases_file_is_valid_and_balanced() -> None:
    assert DEFAULT_CURATED_PATH.is_file()
    lines = [
        line.strip()
        for line in DEFAULT_CURATED_PATH.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    assert 150 <= len(lines) <= 250

    seen_ids: set[str] = set()
    seen_hashes: set[str] = set()
    label_counts = {"CLEAN": 0, "TOXIC": 0}
    observed_tags: set[str] = set()

    for line in lines:
        item = json.loads(line)
        assert item["sample_id"] not in seen_ids
        seen_ids.add(item["sample_id"])
        assert item["label"] in ("CLEAN", "TOXIC")
        assert item["original_label"] in ("CLEAN", "OFFENSIVE", "HATE")
        if item["label"] == "CLEAN":
            assert item["original_label"] == "CLEAN"
        else:
            assert item["original_label"] in ("OFFENSIVE", "HATE")
        assert isinstance(item["slice_tags"], list) and len(item["slice_tags"]) >= 1
        observed_tags.update(item["slice_tags"])
        label_counts[item["label"]] += 1

        text_hash = compute_normalized_text_hash(item["text"])
        assert text_hash not in seen_hashes, f"Trùng normalized_text ở {item['sample_id']}"
        seen_hashes.add(text_hash)

    expected_tags = {
        "teencode",
        "slang",
        "no_diacritics",
        "sarcasm",
        "quote_or_defense",
        "negation",
        "obfuscation",
        "benign_lookalike",
    }
    assert expected_tags.issubset(observed_tags)
    # Hai lớp CLEAN và TOXIC phải cân bằng (mỗi lớp tối thiểu 40%)
    total = label_counts["CLEAN"] + label_counts["TOXIC"]
    assert label_counts["CLEAN"] / total >= 0.40
    assert label_counts["TOXIC"] / total >= 0.40


def test_collect_dataset_offline_with_mock_vihsd_and_curated(tmp_path: Path) -> None:
    vihsd_dir = tmp_path / "vihsd_raw"
    vihsd_dir.mkdir()
    out_dir = tmp_path / "standardized"

    # Tạo bộ ViHSD giả lập có đủ nhãn 0/1/2, dòng rỗng, NaN, nhãn sai và trùng text giữa train/test
    _write_csv(
        vihsd_dir / "train.csv",
        [
            ("Hôm nay trời đẹp quá các bạn ơi!", "0"),
            ("Mày thật là đồ ngu ngốc", "1"),
            ("Đmm cút đi đồ rác rưởi", "2"),
            ("", "0"),
            ("   ", "1"),
            ("NaN", "0"),
            ("Dòng này có nhãn lỗi", "9"),
        ],
    )
    _write_csv(
        vihsd_dir / "dev.csv",
        [
            ("mk ko bik bài này làm ntn", "0"),
            ("đ.m nói nhiều v.c.l", "2"),
        ],
    )
    _write_csv(
        vihsd_dir / "test.csv",
        [
            # Cố ý trùng normalized_text với mẫu 1 của train để kiểm tra thống kê chống leakage
            ("  Hôm   nay trời đẹp quá các bạn ơi! ", "0"),
            ("hom nay ban di hoc khong vay", "0"),
        ],
    )

    summary = collect_and_standardize_dataset(
        vihsd_dir=vihsd_dir,
        curated_path=DEFAULT_CURATED_PATH,
        output_dir=out_dir,
        include_vihsd=True,
    )

    dataset_file = out_dir / "vikids_text_dataset.jsonl"
    summary_file = out_dir / "dataset_summary.json"
    assert dataset_file.is_file()
    assert summary_file.is_file()

    records = [
        json.loads(line)
        for line in dataset_file.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    # 7 mẫu ViHSD hợp lệ (3 train + 2 dev + 2 test) + 200 mẫu curated
    curated_count = sum(1 for r in records if r["source"] == "vikids_curated")
    assert curated_count == 200
    assert len(records) == 7 + curated_count
    assert summary["total_records"] == len(records)
    assert summary["lexicon_version"] == "vi-lexicon-v1"

    # Kiểm tra lọc dòng rỗng / NaN và nhãn sai
    assert summary["dropped_rows"]["empty_or_nan_text"] == 3
    assert summary["dropped_rows"]["invalid_label"] == 1
    assert summary["dropped_rows"]["total"] == 4

    # Kiểm tra phân bố nguồn
    assert summary["by_source"]["vihsd_train"] == {"total": 3, "CLEAN": 1, "TOXIC": 2}
    assert summary["by_source"]["vihsd_dev"] == {"total": 2, "CLEAN": 1, "TOXIC": 1}
    assert summary["by_source"]["vihsd_test"] == {"total": 2, "CLEAN": 2, "TOXIC": 0}
    assert summary["by_source"]["vikids_curated"]["total"] == 200

    # Kiểm tra schema & chuẩn hóa + SHA-256 text_hash khớp normalizer
    by_id = {r["sample_id"]: r for r in records}
    sample_train_1 = by_id["vihsd_train_000001"]
    sample_test_1 = by_id["vihsd_test_000001"]
    expected_norm = normalize_text(sample_train_1["raw_text"]).normalized_text
    assert sample_train_1["normalized_text"] == expected_norm
    assert sample_train_1["text_hash"] == compute_normalized_text_hash(expected_norm)
    assert sample_train_1["text_hash"] == sample_test_1["text_hash"]

    # Kiểm tra gắn thẻ tự động cho teencode, obfuscation, no_diacritics
    assert "teencode" in by_id["vihsd_dev_000001"]["slice_tags"]
    assert "obfuscation" in by_id["vihsd_dev_000002"]["slice_tags"]
    assert "no_diacritics" in by_id["vihsd_test_000002"]["slice_tags"]

    # Kiểm tra phát hiện trùng text_hash chéo nguồn phục vụ P4-02
    dup_stats = summary["duplicate_text_hash_stats"]
    assert dup_stats["duplicate_record_count"] >= 1
    assert dup_stats["cross_source_duplicate_hashes"] >= 1

    # Kiểm tra summary JSON ghi ra đĩa khớp dict trả về
    saved_summary = json.loads(summary_file.read_text(encoding="utf-8"))
    assert saved_summary == summary
    assert summary["vihsd_source_mode"] == "local"
    assert summary["raw_file_sha256"] == {
        "train": _sha256_file(vihsd_dir / "train.csv"),
        "dev": _sha256_file(vihsd_dir / "dev.csv"),
        "test": _sha256_file(vihsd_dir / "test.csv"),
    }


def test_cli_main_with_vihsd_dir_no_curated_and_curated_only(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    vihsd_dir = tmp_path / "vihsd_cli"
    vihsd_dir.mkdir()
    _write_csv(
        vihsd_dir / "train.csv",
        [
            ("Chúc mừng sinh nhật bạn nhé!", "0"),
            ("Đmm cút đi ngay", "2"),
        ],
    )

    out_no_curated = tmp_path / "out_no_curated"
    rc = main(
        [
            "--vihsd-dir",
            str(vihsd_dir),
            "--output-dir",
            str(out_no_curated),
            "--no-curated",
        ]
    )
    assert rc == 0
    stdout_summary = json.loads(capsys.readouterr().out)
    assert stdout_summary["total_records"] == 2
    assert stdout_summary["vihsd_source_mode"] == "local"
    assert set(stdout_summary["by_source"].keys()) == {"vihsd_train"}
    assert stdout_summary["raw_file_sha256"] == {
        "train": _sha256_file(vihsd_dir / "train.csv")
    }

    out_curated_only = tmp_path / "out_curated_only"
    rc_curated = main(
        [
            "--curated-only",
            "--output-dir",
            str(out_curated_only),
        ]
    )
    assert rc_curated == 0
    curated_summary = json.loads(capsys.readouterr().out)
    assert curated_summary["total_records"] == 200
    assert curated_summary["vihsd_source_mode"] == "none"
    assert curated_summary["raw_file_sha256"] == {}
    assert set(curated_summary["by_source"].keys()) == {"vikids_curated"}


def test_detects_label_conflict_hashes_across_same_normalized_text(tmp_path: Path) -> None:
    vihsd_dir = tmp_path / "vihsd_conflict"
    vihsd_dir.mkdir()
    _write_csv(
        vihsd_dir / "train.csv",
        [
            ("Bạn chơi hay quá trời luôn!", "0"),
            ("  bạn   chơi hay quá trời luôn! ", "1"),
        ],
    )

    out_dir = tmp_path / "out_conflict"
    summary = collect_and_standardize_dataset(
        vihsd_dir=vihsd_dir,
        curated_path=None,
        output_dir=out_dir,
        include_vihsd=True,
    )
    dup_stats = summary["duplicate_text_hash_stats"]
    assert dup_stats["unique_text_hashes"] == 1
    assert dup_stats["duplicate_record_count"] == 1
    assert dup_stats["duplicate_hash_groups"] == 1
    assert dup_stats["label_conflict_hashes"] == 1


def test_reads_jsonl_splits_verifies_sha256_and_accurate_obfuscation_slice_tags(
    tmp_path: Path,
) -> None:
    vihsd_dir = tmp_path / "vihsd_jsonl"
    vihsd_dir.mkdir()
    train_jsonl = vihsd_dir / "train.jsonl"
    dev_jsonl = vihsd_dir / "dev.jsonl"

    _write_jsonl(
        train_jsonl,
        [
            {"text": "Chị ấy giỏi thật 🤷‍♀️ đẹp quá!😍", "label": "CLEAN"},
            {"text": "Xem VTV3 lúc 5h30p bài H2SO4 ở TP.HCM", "label": "0"},
            {"text": "Đúng là đồ 0c ch0 n-g-u", "label": "OFFENSIVE"},
        ],
    )
    _write_jsonl(
        dev_jsonl,
        [
            {"raw_text": "Thật sự v.c.l luôn", "original_label": "HATE"},
        ],
    )

    out_dir = tmp_path / "out_jsonl"
    summary = collect_and_standardize_dataset(
        vihsd_dir=vihsd_dir,
        curated_path=None,
        output_dir=out_dir,
        include_vihsd=True,
    )

    assert summary["vihsd_source_mode"] == "local"
    assert summary["raw_file_sha256"] == {
        "train": _sha256_file(train_jsonl),
        "dev": _sha256_file(dev_jsonl),
    }

    records = [
        json.loads(line)
        for line in (out_dir / "vikids_text_dataset.jsonl")
        .read_text(encoding="utf-8")
        .splitlines()
        if line.strip()
    ]
    by_id = {r["sample_id"]: r for r in records}
    # Không gắn nhầm thẻ obfuscation cho emoji ZWJ, word!emoji, VTV3, 5h30p, H2SO4, TP.HCM
    assert "obfuscation" not in by_id["vihsd_train_000001"]["slice_tags"]
    assert "obfuscation" not in by_id["vihsd_train_000002"]["slice_tags"]
    # Vẫn gắn thẻ obfuscation cho hành vi lách luật thực sự
    assert "obfuscation" in by_id["vihsd_train_000003"]["slice_tags"]
    assert "obfuscation" in by_id["vihsd_dev_000001"]["slice_tags"]
    assert summary["by_slice_tag"]["obfuscation"] == 2


def test_error_branches_missing_dir_missing_splits_and_unsupported_format(
    tmp_path: Path,
) -> None:
    # Thiếu thư mục ViHSD
    with pytest.raises(FileNotFoundError):
        collect_and_standardize_dataset(
            vihsd_dir=tmp_path / "does_not_exist",
            curated_path=None,
            output_dir=tmp_path / "out_err1",
            include_vihsd=True,
        )

    # Thư mục tồn tại nhưng không có tệp split train/dev/test
    empty_dir = tmp_path / "empty_vihsd"
    empty_dir.mkdir()
    with pytest.raises(FileNotFoundError):
        collect_and_standardize_dataset(
            vihsd_dir=empty_dir,
            curated_path=None,
            output_dir=tmp_path / "out_err2",
            include_vihsd=True,
        )

    # Thiếu tệp curated
    with pytest.raises(FileNotFoundError):
        collect_and_standardize_dataset(
            vihsd_dir=None,
            curated_path=tmp_path / "missing_curated.jsonl",
            output_dir=tmp_path / "out_err3",
            include_vihsd=False,
        )

    # Định dạng tệp không được hỗ trợ
    bad_file = tmp_path / "train.txt"
    bad_file.write_text("hello\n", encoding="utf-8")
    with pytest.raises(ValueError, match="Định dạng tệp không được hỗ trợ"):
        _iter_table_rows(bad_file)
