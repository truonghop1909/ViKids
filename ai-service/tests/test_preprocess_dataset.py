import json
from pathlib import Path
import random
from typing import Any

import pytest

from app.pipelines.text.normalizer import compute_normalized_text_hash, normalize_text
from training.collect_dataset import DEFAULT_CURATED_PATH, collect_and_standardize_dataset
from training.preprocess_dataset import (
    ID_TO_LABEL,
    LABEL_TO_ID,
    REQUIRED_EVAL_SLICES,
    _resolve_record_label,
    main,
    preprocess_dataset,
    verify_no_data_leakage,
)


def _write_jsonl(path: Path, rows: list[dict[str, Any]]) -> None:
    with path.open("w", encoding="utf-8", newline="\n") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def _read_jsonl(path: Path) -> list[dict[str, Any]]:
    return [
        json.loads(line)
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]


def _make_record(
    sample_id: str,
    source: str,
    raw_text: str,
    label: str,
    original_label: str | None = None,
    slice_tags: list[str] | None = None,
    include_norm_and_hash: bool = True,
    extra: dict[str, Any] | None = None,
) -> dict[str, Any]:
    rec: dict[str, Any] = {
        "sample_id": sample_id,
        "source": source,
        "raw_text": raw_text,
        "label": label,
        "original_label": original_label or ("CLEAN" if label == "CLEAN" else "OFFENSIVE"),
        "slice_tags": slice_tags or [],
    }
    if include_norm_and_hash:
        norm = normalize_text(raw_text)
        rec["normalized_text"] = norm.normalized_text
        rec["text_hash"] = compute_normalized_text_hash(norm)
    if extra:
        rec.update(extra)
    return rec


def test_zero_data_leakage_across_vihsd_and_curated_variants(tmp_path: Path) -> None:
    # Cố ý chèn bản ghi trùng câu, khác hoa/thường/khoảng trắng/teencode chuẩn hóa cùng text_hash
    # trải dài trên vihsd_train, vihsd_dev, vihsd_test và vikids_curated
    rows = [
        # Nhóm trùng 1 (CLEAN) xuất hiện ở train + dev + test (biến thể hoa/thường/khoảng trắng)
        _make_record("tr_1", "vihsd_train", "Hôm nay trời đẹp quá các bạn ơi!", "CLEAN"),
        _make_record(
            "dv_1",
            "vihsd_dev",
            "  hôm   nay trời đẹp quá các bạn ơi!  ",
            "CLEAN",
            slice_tags=["slang"],
            include_norm_and_hash=False,
        ),
        _make_record(
            "te_1",
            "vihsd_test",
            "HÔM NAY TRỜI ĐẸP QUÁ CÁC BẠN ƠI!",
            "CLEAN",
            slice_tags=["benign_lookalike"],
        ),
        # Nhóm trùng 2 (teencode chuẩn hóa ra cùng text_hash giữa vihsd_train và vikids_curated)
        _make_record(
            "tr_2",
            "vihsd_train",
            "mk ko bik làm bài tập toán này",
            "CLEAN",
            slice_tags=["teencode"],
            include_norm_and_hash=False,
        ),
        _make_record(
            "cur_dup",
            "vikids_curated",
            "Mình không biết làm bài tập toán này",
            "CLEAN",
            slice_tags=["negation"],
            include_norm_and_hash=False,
        ),
        # Nhóm trùng 3 (TOXIC OFFENSIVE + HATE cùng text_hash giữa train và dev)
        _make_record("tr_3", "vihsd_train", "Đồ ngu ngốc vô dụng thật sự", "TOXIC", "OFFENSIVE"),
        _make_record("dv_2", "vihsd_dev", "đồ ngu ngốc vô dụng thật sự", "TOXIC", "HATE"),
        # Các mẫu độc lập
        _make_record("tr_4", "vihsd_train", "Chúc các bạn thi cuối kỳ điểm cao", "CLEAN"),
        _make_record("tr_5", "vihsd_train", "Mày biến khỏi nhóm này ngay đi", "TOXIC", "HATE"),
        _make_record("dv_3", "vihsd_dev", "Lớp mình chiều nay học nhóm môn văn", "CLEAN"),
        _make_record("te_2", "vihsd_test", "Thằng ăn hại này làm hỏng hết việc", "TOXIC", "HATE"),
        # Thêm vài mẫu curated độc lập để val/test đều có mặt
        _make_record(
            "cur_1", "vikids_curated", "Câu mỉa mai an toàn số một", "CLEAN", slice_tags=["sarcasm"]
        ),
        _make_record(
            "cur_2", "vikids_curated", "Câu mỉa mai an toàn số hai", "CLEAN", slice_tags=["sarcasm"]
        ),
        _make_record(
            "cur_3", "vikids_curated", "Câu mỉa mai an toàn số ba", "CLEAN", slice_tags=["sarcasm"]
        ),
    ]

    input_file = tmp_path / "standardized.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "processed"

    manifest = preprocess_dataset(
        input_path=input_file,
        output_dir=out_dir,
        seed=42,
        overlap_priority="test_val_train",
    )

    train_rows = _read_jsonl(out_dir / "train.jsonl")
    val_rows = _read_jsonl(out_dir / "val.jsonl")
    test_rows = _read_jsonl(out_dir / "test.jsonl")

    # Kiểm tra leakage_audit trong manifest và tự kiểm chứng độc lập
    audit = manifest["leakage_audit"]
    assert audit["passed"] is True
    assert audit["train_val_overlap"] == 0
    assert audit["train_test_overlap"] == 0
    assert audit["val_test_overlap"] == 0
    assert audit["sample_id_overlap"] == 0
    assert audit["raw_text_train_val_overlap"] == 0
    assert audit["raw_text_train_test_overlap"] == 0
    assert audit["raw_text_val_test_overlap"] == 0

    train_hashes = {r["text_hash"] for r in train_rows}
    val_hashes = {r["text_hash"] for r in val_rows}
    test_hashes = {r["text_hash"] for r in test_rows}
    assert not (train_hashes & val_hashes)
    assert not (train_hashes & test_hashes)
    assert not (val_hashes & test_hashes)

    # Nhóm trùng 1 (train+dev+test) phải đi vào test theo overlap_priority="test_val_train"
    # và hợp nhất đủ slice_tags ["benign_lookalike", "slang"]
    h1 = compute_normalized_text_hash("Hôm nay trời đẹp quá các bạn ơi!")
    assert h1 in test_hashes
    assert h1 not in train_hashes and h1 not in val_hashes
    rec_h1 = next(r for r in test_rows if r["text_hash"] == h1)
    assert rec_h1["slice_tags"] == ["benign_lookalike", "slang"]

    # Nhóm trùng 2 (teencode vihsd_train + vikids_curated) chỉ xuất hiện 1 lần ở train
    # và ưu tiên đại diện vikids_curated kèm gộp cả 2 slice_tags
    h2 = compute_normalized_text_hash("Mình không biết làm bài tập toán này")
    assert h2 in train_hashes
    assert h2 not in val_hashes and h2 not in test_hashes
    rec_h2 = next(r for r in train_rows if r["text_hash"] == h2)
    assert rec_h2["source"] == "vikids_curated"
    assert rec_h2["slice_tags"] == ["negation", "teencode"]

    # Nhóm trùng 3 (OFFENSIVE ở train + HATE ở dev) phải đi vào val và giữ mức nghiêm trọng HATE
    h3 = compute_normalized_text_hash("Đồ ngu ngốc vô dụng thật sự")
    assert h3 in val_hashes
    rec_h3 = next(r for r in val_rows if r["text_hash"] == h3)
    assert rec_h3["label"] == "TOXIC"
    assert rec_h3["label_id"] == 1
    assert rec_h3["original_label"] == "HATE"

    # Kiểm tra kiểm định fail-closed khi có rò rỉ nhân tạo (text_hash, sample_id, group_id)
    with pytest.raises(RuntimeError, match="Data Leakage"):
        verify_no_data_leakage({"train": [rec_h1], "val": [rec_h1], "test": []})

    with pytest.raises(RuntimeError, match="Data Leakage"):
        verify_no_data_leakage(
            {
                "train": [{**rec_h1, "sample_id": "dup_sid", "text_hash": "h_a", "raw_text": "a"}],
                "val": [{**rec_h1, "sample_id": "dup_sid", "text_hash": "h_b", "raw_text": "b"}],
                "test": [],
            }
        )

    with pytest.raises(RuntimeError, match="Data Leakage"):
        verify_no_data_leakage(
            {
                "train": [
                    {
                        **rec_h1,
                        "sample_id": "s_a",
                        "text_hash": "h_a",
                        "raw_text": "a",
                        "group_id": "post_id:p1",
                    }
                ],
                "val": [
                    {
                        **rec_h1,
                        "sample_id": "s_b",
                        "text_hash": "h_b",
                        "raw_text": "b",
                        "group_id": "post_id:p1",
                    }
                ],
                "test": [],
            }
        )

    # Kiểm tra chế độ overlap_priority="train_val_test" giữ bản ghi trùng ở train
    out_tvt = tmp_path / "processed_tvt"
    manifest_tvt = preprocess_dataset(
        input_path=input_file,
        output_dir=out_tvt,
        seed=42,
        overlap_priority="train_val_test",
    )
    assert manifest_tvt["leakage_audit"]["passed"] is True
    tvt_train_hashes = {r["text_hash"] for r in _read_jsonl(out_tvt / "train.jsonl")}
    tvt_test_hashes = {r["text_hash"] for r in _read_jsonl(out_tvt / "test.jsonl")}
    assert h1 in tvt_train_hashes
    assert h1 not in tvt_test_hashes


def test_group_aware_split_keeps_same_conversation_and_post_in_one_split(tmp_path: Path) -> None:
    rows: list[dict[str, Any]] = []
    # Tạo 12 hội thoại (conversation_id) và 12 bài đăng (post_id), mỗi nhóm gồm 3 câu khác nhau
    for i in range(12):
        lbl = "TOXIC" if i % 3 == 0 else "CLEAN"
        for j in range(3):
            rows.append(
                _make_record(
                    f"conv_{i}_{j}",
                    "vikids_chat_report",
                    f"Tin nhắn số {j} trong hội thoại thứ {i} ở lớp học",
                    lbl if j == 0 else "CLEAN",
                    extra={"conversation_id": f"conv-{i}"},
                )
            )
    for i in range(12):
        lbl = "TOXIC" if i % 3 == 0 else "CLEAN"
        for j in range(3):
            rows.append(
                _make_record(
                    f"post_{i}_{j}",
                    "vikids_post_thread",
                    f"Bình luận số {j} dưới bài đăng thứ {i} ở câu lạc bộ",
                    lbl if j == 0 else "CLEAN",
                    extra={"post_id": f"post-{i}"},
                )
            )

    input_file = tmp_path / "grouped.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "processed_grouped"

    manifest = preprocess_dataset(
        input_path=input_file,
        output_dir=out_dir,
        seed=42,
        resplit_all=True,
        train_ratio=0.7,
        val_ratio=0.15,
        test_ratio=0.15,
    )

    assert manifest["leakage_audit"]["passed"] is True
    assert manifest["leakage_audit"]["group_id_overlap"] == 0

    group_to_splits: dict[str, set[str]] = {}
    for split_name in ("train", "val", "test"):
        split_rows = _read_jsonl(out_dir / f"{split_name}.jsonl")
        assert len(split_rows) > 0
        for row in split_rows:
            assert "group_id" in row
            group_to_splits.setdefault(row["group_id"], set()).add(split_name)

    # Mỗi conversation_id và post_id chỉ được nằm trong ĐÚNG 1 split
    assert len(group_to_splits) == 24
    for gid, splits in group_to_splits.items():
        assert len(splits) == 1, f"Nhóm {gid} bị tách qua nhiều split: {splits}"


def test_label_conflict_detection_and_policies(tmp_path: Path) -> None:
    rows = [
        # Xung đột hòa 1 CLEAN vs 1 TOXIC trên cùng text_hash
        _make_record("c1", "vihsd_train", "Câu gây tranh cãi số một", "CLEAN"),
        _make_record("c2", "vihsd_test", "  câu   gây tranh cãi số một ", "TOXIC", "OFFENSIVE"),
        # Xung đột đa số 2 TOXIC vs 1 CLEAN trên cùng text_hash
        _make_record("m1", "vihsd_train", "Câu đa số độc hại số hai", "TOXIC", "HATE"),
        _make_record("m2", "vihsd_dev", "câu đa số độc hại số hai", "TOXIC", "OFFENSIVE"),
        _make_record("m3", "vihsd_test", "CÂU ĐA SỐ ĐỘC HẠI SỐ HAI", "CLEAN"),
        # Các mẫu bình thường
        _make_record("ok1", "vihsd_train", "Hôm nay đi học vui quá", "CLEAN"),
        _make_record("ok2", "vihsd_dev", "Bài tập hôm nay dễ hiểu", "CLEAN"),
        _make_record("ok3", "vihsd_test", "Đồ ăn hại biến đi ngay", "TOXIC", "HATE"),
    ]
    input_file = tmp_path / "conflicts.jsonl"
    _write_jsonl(input_file, rows)

    # 1. Mặc định conflict_policy="drop": loại bỏ cả 2 nhóm xung đột (5 bản ghi)
    out_drop = tmp_path / "out_drop"
    manifest_drop = preprocess_dataset(
        input_path=input_file, output_dir=out_drop, seed=42, conflict_policy="drop"
    )
    dedup_drop = manifest_drop["deduplication_and_filtering"]
    assert dedup_drop["label_conflict_hashes_detected"] == 2
    assert dedup_drop["label_conflict_records_detected"] == 5
    assert dedup_drop["label_conflict_hashes_dropped"] == 2
    assert dedup_drop["label_conflict_records_dropped"] == 5
    assert dedup_drop["output_total_records"] == 3

    # 2. conflict_policy="majority": giữ nhóm đa số (TOXIC/HATE), vẫn loại nhóm hòa 1-1
    out_maj = tmp_path / "out_maj"
    manifest_maj = preprocess_dataset(
        input_path=input_file, output_dir=out_maj, seed=42, conflict_policy="majority"
    )
    dedup_maj = manifest_maj["deduplication_and_filtering"]
    assert dedup_maj["label_conflict_hashes_detected"] == 2
    assert dedup_maj["label_conflict_hashes_dropped"] == 1
    assert dedup_maj["label_conflict_records_dropped"] == 2
    assert dedup_maj["output_total_records"] == 4

    # 3. conflict_policy="prefer_toxic": giữ cả 2 nhóm với nhãn TOXIC
    out_tox = tmp_path / "out_tox"
    manifest_tox = preprocess_dataset(
        input_path=input_file, output_dir=out_tox, seed=42, conflict_policy="prefer_toxic"
    )
    dedup_tox = manifest_tox["deduplication_and_filtering"]
    assert dedup_tox["label_conflict_hashes_dropped"] == 0
    assert dedup_tox["output_total_records"] == 5


def test_determinism_same_seed_identical_and_different_seed_differs(tmp_path: Path) -> None:
    # Dùng bộ 200 mẫu curated thật từ P4-01 để vừa kiểm tra tái lập, vừa kiểm tra phủ 8 slice
    std_dir = tmp_path / "standardized"
    collect_and_standardize_dataset(
        vihsd_dir=None,
        curated_path=DEFAULT_CURATED_PATH,
        output_dir=std_dir,
        include_vihsd=False,
    )
    input_file = std_dir / "vikids_text_dataset.jsonl"

    out_run1 = tmp_path / "run1_seed42"
    out_run2 = tmp_path / "run2_seed42"
    out_seed99 = tmp_path / "run3_seed99"

    m1 = preprocess_dataset(input_path=input_file, output_dir=out_run1, seed=42)
    m2 = preprocess_dataset(input_path=input_file, output_dir=out_run2, seed=42)
    m99 = preprocess_dataset(input_path=input_file, output_dir=out_seed99, seed=99)

    # Chạy 2 lần với seed=42 phải khớp 100% từng dòng (byte-for-byte)
    for split_name in ("train", "val", "test"):
        b1 = (out_run1 / f"{split_name}.jsonl").read_bytes()
        b2 = (out_run2 / f"{split_name}.jsonl").read_bytes()
        assert b1 == b2
    assert m1["output_files_sha256"] == m2["output_files_sha256"]

    # Đổi seed=99 phải tạo thứ tự / phân bổ khác
    assert m1["output_files_sha256"] != m99["output_files_sha256"]

    # Kiểm tra phủ đủ cả 8 slice_tags bắt buộc trên cả val & test (phục vụ P4-05)
    coverage = m1["slice_coverage_check"]
    assert coverage["all_required_slices_in_val"] is True
    assert coverage["all_required_slices_in_test"] is True
    assert coverage["missing_in_val"] == []
    assert coverage["missing_in_test"] == []
    for tag in REQUIRED_EVAL_SLICES:
        assert m1["splits"]["val"]["by_slice_tag"].get(tag, 0) >= 1
        assert m1["splits"]["test"]["by_slice_tag"].get(tag, 0) >= 1

    # Kiểm tra mapping nhãn rõ ràng CLEAN -> 0, TOXIC -> 1 & đủ schema đầu ra
    assert m1["label_mapping"]["binary_to_id"] == LABEL_TO_ID
    assert m1["label_mapping"]["id_to_binary"] == {str(k): v for k, v in ID_TO_LABEL.items()}
    required_keys = {
        "sample_id",
        "source",
        "raw_text",
        "normalized_text",
        "label",
        "label_id",
        "original_label",
        "slice_tags",
        "text_hash",
        "split",
    }
    for split_name in ("train", "val", "test"):
        rows = _read_jsonl(out_run1 / f"{split_name}.jsonl")
        assert len(rows) > 0
        # Mỗi tập đều có cả CLEAN và TOXIC (phân tầng cân bằng)
        labels_present = {r["label"] for r in rows}
        assert labels_present == {"CLEAN", "TOXIC"}
        for row in rows:
            assert required_keys.issubset(row.keys())
            assert row["split"] == split_name
            assert row["label_id"] == LABEL_TO_ID[row["label"]]
            assert ID_TO_LABEL[row["label_id"]] == row["label"]


def test_cli_main_resplit_all_and_validation_errors(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    rows = [
        _make_record(f"s_{i:03d}", "vihsd_train", f"Câu sạch số {i} ở trường học", "CLEAN")
        for i in range(16)
    ] + [
        _make_record(f"t_{i:03d}", "vihsd_train", f"Câu độc hại số {i} đáng bị nhắc", "TOXIC")
        for i in range(4)
    ]
    # Thêm dòng rỗng và nhãn lỗi để kiểm tra bộ đếm lọc
    rows.append(
        {"sample_id": "bad_1", "source": "vihsd_train", "raw_text": "   ", "label": "CLEAN"}
    )
    rows.append(
        {"sample_id": "bad_2", "source": "vihsd_train", "raw_text": "Câu nhãn sai", "label": "99"}
    )

    input_file = tmp_path / "cli_input.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "cli_out"

    rc = main(
        [
            "--input",
            str(input_file),
            "--output-dir",
            str(out_dir),
            "--seed",
            "42",
            "--resplit-all",
            "--train-ratio",
            "0.8",
            "--val-ratio",
            "0.1",
            "--test-ratio",
            "0.1",
        ]
    )
    assert rc == 0
    stdout_manifest = json.loads(capsys.readouterr().out)
    assert stdout_manifest["mode"] == "resplit-all"
    assert stdout_manifest["seed"] == 42
    assert stdout_manifest["deduplication_and_filtering"]["dropped_invalid_or_empty"] == 2
    assert stdout_manifest["deduplication_and_filtering"]["output_total_records"] == 20
    assert stdout_manifest["leakage_audit"]["passed"] is True
    assert (out_dir / "split_manifest.json").is_file()

    # Tỷ lệ sai tổng != 1.0 phải báo ValueError
    with pytest.raises(ValueError, match="Tổng tỷ lệ"):
        preprocess_dataset(
            input_path=input_file,
            output_dir=tmp_path / "bad_ratio",
            train_ratio=0.7,
            val_ratio=0.2,
            test_ratio=0.2,
        )

    # Tệp đầu vào không tồn tại phải báo FileNotFoundError
    with pytest.raises(FileNotFoundError):
        preprocess_dataset(
            input_path=tmp_path / "missing.jsonl",
            output_dir=tmp_path / "missing_out",
        )


def test_preserve_vihsd_group_integrity_multi_keys_dedup_and_reload(tmp_path: Path) -> None:
    rows = [
        # 1. Nhóm post_id vắt ngang vihsd_train & vihsd_test (khác câu)
        _make_record(
            "cross_tr",
            "vihsd_train",
            "Bình luận mở đầu trong bài viết vắt ngang",
            "CLEAN",
            extra={"post_id": "p_cross"},
        ),
        _make_record(
            "cross_te",
            "vihsd_test",
            "Bình luận phản hồi cùng bài viết vắt ngang",
            "TOXIC",
            "OFFENSIVE",
            extra={"post_id": "p_cross"},
        ),
        # 2. Bản ghi có ĐỒNG THỜI group_id + post_id đi cùng bản ghi chỉ có post_id ở split khác
        _make_record(
            "multi_tr",
            "vihsd_train",
            "Nội dung nằm trong nhóm cộng đồng và bài viết p_multi",
            "CLEAN",
            extra={"group_id": "g_multi", "post_id": "p_multi"},
        ),
        _make_record(
            "multi_te",
            "vihsd_test",
            "Bình luận chỉ gắn post_id p_multi ở nguồn test",
            "CLEAN",
            extra={"post_id": "p_multi"},
        ),
        # 3. Dedup giữa vikids_curated (không có post_id -> được chọn làm rep)
        #    và vihsd_train (post_id="p_dedup"), cùng câu khác ở vihsd_test (post_id="p_dedup")
        _make_record(
            "dedup_cur",
            "vikids_curated",
            "Câu trùng giữa curated và vihsd có nhóm",
            "CLEAN",
        ),
        _make_record(
            "dedup_tr",
            "vihsd_train",
            "  câu trùng giữa curated và vihsd có nhóm  ",
            "CLEAN",
            extra={"post_id": "p_dedup"},
        ),
        _make_record(
            "dedup_te",
            "vihsd_test",
            "Câu khác nhưng cùng bài đăng p_dedup",
            "CLEAN",
            extra={"post_id": "p_dedup"},
        ),
        # Bản ghi nền để các split đều không rỗng
        _make_record("bg_tr", "vihsd_train", "Bài viết học tập bình thường ở lớp", "CLEAN"),
        _make_record("bg_dv", "vihsd_dev", "Hôm nay lớp mình thi kéo co rất vui", "CLEAN"),
    ]

    input_file = tmp_path / "preserve_groups.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "out_preserve_groups"

    manifest = preprocess_dataset(
        input_path=input_file,
        output_dir=out_dir,
        seed=42,
        overlap_priority="test_val_train",
    )
    assert manifest["mode"] == "preserve-vihsd"
    assert manifest["leakage_audit"]["passed"] is True
    assert manifest["leakage_audit"]["group_id_overlap"] == 0

    train_rows = _read_jsonl(out_dir / "train.jsonl")
    val_rows = _read_jsonl(out_dir / "val.jsonl")
    test_rows = _read_jsonl(out_dir / "test.jsonl")

    train_ids = {r["sample_id"] for r in train_rows}
    val_ids = {r["sample_id"] for r in val_rows}
    test_ids = {r["sample_id"] for r in test_rows}

    # Cả 3 nhóm vắt ngang train & test đều phải gom trọn về test theo test_val_train
    assert {"cross_tr", "cross_te"}.issubset(test_ids)
    assert {"multi_tr", "multi_te"}.issubset(test_ids)
    assert {"dedup_cur", "dedup_te"}.issubset(test_ids)
    assert not ({"cross_tr", "multi_tr", "dedup_cur"} & (train_ids | val_ids))

    # Kiểm tra bảo toàn group_id + group_ids khi 1 dòng có nhiều khóa nhóm
    rec_multi = next(r for r in test_rows if r["sample_id"] == "multi_tr")
    assert rec_multi["group_id"] == "group_id:g_multi"
    assert rec_multi["group_ids"] == ["group_id:g_multi", "post_id:p_multi"]

    # Kiểm tra dedup giữa rep (không có post_id) và bản ghi có post_id KHÔNG làm rơi group_id
    rec_dedup = next(r for r in test_rows if r["sample_id"] == "dedup_cur")
    assert rec_dedup["source"] == "vikids_curated"
    assert rec_dedup["group_id"] == "post_id:p_dedup"
    assert "group_ids" not in rec_dedup

    # Kiểm tra tái nạp JSONL đầu ra (đã có group_id="post_id:..." và group_ids=[...])
    # tuyệt đối không bị double-prefix thành "group_id:post_id:..."
    reloaded_input = tmp_path / "reloaded.jsonl"
    _write_jsonl(reloaded_input, train_rows + val_rows + test_rows)
    out_reload = tmp_path / "out_reloaded"
    manifest_reload = preprocess_dataset(
        input_path=reloaded_input,
        output_dir=out_reload,
        seed=42,
        overlap_priority="test_val_train",
    )
    assert manifest_reload["leakage_audit"]["passed"] is True
    assert manifest_reload["leakage_audit"]["group_id_overlap"] == 0

    reloaded_all = (
        _read_jsonl(out_reload / "train.jsonl")
        + _read_jsonl(out_reload / "val.jsonl")
        + _read_jsonl(out_reload / "test.jsonl")
    )
    reloaded_cross = next(r for r in reloaded_all if r["sample_id"] == "cross_tr")
    assert reloaded_cross["group_id"] == "post_id:p_cross"
    reloaded_multi = next(r for r in reloaded_all if r["sample_id"] == "multi_tr")
    assert reloaded_multi["group_id"] == "group_id:g_multi"
    assert reloaded_multi["group_ids"] == ["group_id:g_multi", "post_id:p_multi"]


def test_stale_normalized_text_recomputed_from_raw_text_prevents_leakage(tmp_path: Path) -> None:
    rows = [
        {
            "sample_id": "stale_tr",
            "source": "vihsd_train",
            "raw_text": "  HÔM   NAY   mk ko đi học đâu  ",
            "normalized_text": "LEGACY_UNNORMALIZED_V0_A",
            "text_hash": "0" * 64,
            "label": "CLEAN",
            "original_label": "CLEAN",
            "slice_tags": ["teencode"],
        },
        {
            "sample_id": "stale_te",
            "source": "vihsd_test",
            "raw_text": "hôm nay mình không đi học đâu",
            "normalized_text": "LEGACY_UNNORMALIZED_V0_B",
            "text_hash": "1" * 64,
            "label": "CLEAN",
            "original_label": "CLEAN",
            "slice_tags": ["negation"],
        },
        _make_record("ok_tr", "vihsd_train", "Chiều nay đi đá bóng ở sân trường", "CLEAN"),
        _make_record("ok_dv", "vihsd_dev", "Đồ vô dụng biến đi cho khuất mắt", "TOXIC", "HATE"),
    ]

    input_file = tmp_path / "stale_norm.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "out_stale_norm"

    manifest = preprocess_dataset(input_path=input_file, output_dir=out_dir, seed=42)
    assert manifest["leakage_audit"]["passed"] is True
    assert manifest["deduplication_and_filtering"]["exact_or_normalized_duplicates_merged"] == 1
    assert manifest["deduplication_and_filtering"]["output_total_records"] == 3

    expected_norm = normalize_text("hôm nay mình không đi học đâu")
    expected_hash = compute_normalized_text_hash(expected_norm)

    train_rows = _read_jsonl(out_dir / "train.jsonl")
    test_rows = _read_jsonl(out_dir / "test.jsonl")
    assert all(r["text_hash"] != expected_hash for r in train_rows)
    merged = next(r for r in test_rows if r["text_hash"] == expected_hash)
    assert merged["normalized_text"] == expected_norm.normalized_text
    assert merged["slice_tags"] == ["negation", "teencode"]


def test_resolve_record_label_fail_closed_and_unique_sample_id_loop(tmp_path: Path) -> None:
    # Kiểm tra trực tiếp các nhánh fail-closed của _resolve_record_label (RULE-M02)
    assert _resolve_record_label({"label": "99", "original_label": "CLEAN"}) is None
    assert _resolve_record_label({"label": "CLEAN", "label_id": 1}) is None
    assert _resolve_record_label({"label": "CLEAN", "original_label": "HATE"}) is None
    assert (
        _resolve_record_label({"label": "TOXIC", "original_label": "HATE", "label_id": 0})
        is None
    )
    assert _resolve_record_label({"label": "CLEAN", "label_id": "invalid"}) is None
    assert _resolve_record_label({}) is None

    # Các ca hợp lệ và nhất quán
    assert _resolve_record_label(
        {"label": "TOXIC", "original_label": "HATE", "label_id": 1}
    ) == ("TOXIC", "HATE")
    assert _resolve_record_label({"label": "CLEAN", "original_label": "CLEAN", "label_id": 0}) == (
        "CLEAN",
        "CLEAN",
    )
    assert _resolve_record_label({"label_id": 2}) == ("TOXIC", "HATE")

    # Kiểm tra đầu cuối: loại 3 dòng lỗi nhãn + chống đụng sample_id nhiều lần qua vòng while
    text_a = "Câu hợp lệ thứ nhất trùng sample_id"
    text_b = "Câu hợp lệ thứ hai trùng sample_id"
    hash_b = compute_normalized_text_hash(text_b)

    rows = [
        {
            "sample_id": "bad_1",
            "source": "vihsd_train",
            "raw_text": "a",
            "label": "99",
            "original_label": "CLEAN",
        },
        {
            "sample_id": "bad_2",
            "source": "vihsd_train",
            "raw_text": "b",
            "label": "CLEAN",
            "label_id": 1,
        },
        {
            "sample_id": "bad_3",
            "source": "vihsd_train",
            "raw_text": "c",
            "label": "CLEAN",
            "original_label": "HATE",
        },
        # 2 bản ghi trùng sample_id="dup" kèm 1 bản ghi chiếm sẵn "dup_<hash_b[:8]>"
        _make_record("dup", "vihsd_train", text_a, "CLEAN"),
        _make_record("dup", "vihsd_dev", text_b, "CLEAN"),
        _make_record(f"dup_{hash_b[:8]}", "vihsd_train", "Câu chiếm sẵn hậu tố thứ nhất", "CLEAN"),
        _make_record("ok_te", "vihsd_test", "Đồ ăn hại không làm được gì", "TOXIC", "HATE"),
    ]
    input_file = tmp_path / "label_and_sid.jsonl"
    _write_jsonl(input_file, rows)
    out_dir = tmp_path / "out_label_and_sid"

    manifest = preprocess_dataset(input_path=input_file, output_dir=out_dir, seed=42)
    assert manifest["deduplication_and_filtering"]["dropped_invalid_or_empty"] == 3
    assert manifest["deduplication_and_filtering"]["output_total_records"] == 4
    assert manifest["leakage_audit"]["passed"] is True
    assert manifest["leakage_audit"]["sample_id_overlap"] == 0
    assert manifest["leakage_audit"]["within_split_duplicate_sample_ids"] == 0

    all_rows = (
        _read_jsonl(out_dir / "train.jsonl")
        + _read_jsonl(out_dir / "val.jsonl")
        + _read_jsonl(out_dir / "test.jsonl")
    )
    emitted_ids = [r["sample_id"] for r in all_rows]
    assert len(emitted_ids) == len(set(emitted_ids)) == 4
    assert f"dup_{hash_b[:8]}_2" in emitted_ids


def test_input_row_order_invariance_gives_identical_sha256(tmp_path: Path) -> None:
    base_rows = [
        _make_record(
            "tr_1",
            "vihsd_train",
            "Hôm nay trời rất mát mẻ",
            "CLEAN",
            extra={"post_id": "p1"},
        ),
        _make_record(
            "te_1",
            "vihsd_test",
            "Bình luận tiếp theo cùng bài p1",
            "TOXIC",
            "OFFENSIVE",
            extra={"post_id": "p1"},
        ),
        _make_record(
            "tr_2",
            "vihsd_train",
            "  mk ko bik làm bài này  ",
            "CLEAN",
            slice_tags=["teencode"],
        ),
        _make_record(
            "cur_2",
            "vikids_curated",
            "Mình không biết làm bài này",
            "CLEAN",
            slice_tags=["negation"],
        ),
        _make_record(
            "dv_1",
            "vihsd_dev",
            "Câu này ở tập dev kiểm tra hội thoại",
            "CLEAN",
            extra={"conversation_id": "c9", "group_id": "g9"},
        ),
        _make_record(
            "tr_3",
            "vihsd_train",
            "Câu thứ hai trong hội thoại c9",
            "TOXIC",
            "HATE",
            extra={"conversation_id": "c9"},
        ),
        _make_record(
            "cur_3", "vikids_curated", "Mỉa mai nhẹ nhàng số 1", "CLEAN", slice_tags=["sarcasm"]
        ),
        _make_record(
            "cur_4", "vikids_curated", "Mỉa mai nhẹ nhàng số 2", "CLEAN", slice_tags=["sarcasm"]
        ),
        _make_record(
            "cur_5", "vikids_curated", "Mỉa mai nhẹ nhàng số 3", "CLEAN", slice_tags=["sarcasm"]
        ),
    ]

    reversed_rows = list(reversed(base_rows))
    shuffled_rows = list(base_rows)
    random.Random(12345).shuffle(shuffled_rows)

    in_orig = tmp_path / "orig.jsonl"
    in_rev = tmp_path / "rev.jsonl"
    in_shuf = tmp_path / "shuf.jsonl"
    _write_jsonl(in_orig, base_rows)
    _write_jsonl(in_rev, reversed_rows)
    _write_jsonl(in_shuf, shuffled_rows)

    out_orig = tmp_path / "out_orig"
    out_rev = tmp_path / "out_rev"
    out_shuf = tmp_path / "out_shuf"

    m_orig = preprocess_dataset(input_path=in_orig, output_dir=out_orig, seed=42)
    m_rev = preprocess_dataset(input_path=in_rev, output_dir=out_rev, seed=42)
    m_shuf = preprocess_dataset(input_path=in_shuf, output_dir=out_shuf, seed=42)

    assert m_orig["output_files_sha256"] == m_rev["output_files_sha256"]
    assert m_orig["output_files_sha256"] == m_shuf["output_files_sha256"]
    for split_name in ("train", "val", "test"):
        assert (out_orig / f"{split_name}.jsonl").read_bytes() == (
            out_rev / f"{split_name}.jsonl"
        ).read_bytes()
        assert (out_orig / f"{split_name}.jsonl").read_bytes() == (
            out_shuf / f"{split_name}.jsonl"
        ).read_bytes()


def test_verify_no_data_leakage_fail_closed_raw_text_within_split_and_group_ids() -> None:
    base = {
        "sample_id": "s1",
        "text_hash": "h1",
        "raw_text": "Nội dung mẫu kiểm định",
    }

    # 1. Rò rỉ raw_text giữa train và val dù text_hash & sample_id khác nhau
    with pytest.raises(RuntimeError, match="raw_text_train_val_overlap"):
        verify_no_data_leakage(
            {
                "train": [base],
                "val": [
                    {
                        **base,
                        "sample_id": "s2",
                        "text_hash": "h2",
                        "raw_text": "  Nội dung mẫu kiểm định  ",
                    }
                ],
                "test": [],
            }
        )

    # 2. Trùng text_hash ngay bên trong cùng 1 split
    with pytest.raises(RuntimeError, match="within_split_duplicate_text_hashes"):
        verify_no_data_leakage(
            {
                "train": [
                    base,
                    {**base, "sample_id": "s2", "raw_text": "Nội dung khác nhưng trùng hash"},
                ],
                "val": [],
                "test": [],
            }
        )

    # 3. Trùng sample_id ngay bên trong cùng 1 split
    with pytest.raises(RuntimeError, match="within_split_duplicate_sample_ids"):
        verify_no_data_leakage(
            {
                "train": [
                    base,
                    {**base, "text_hash": "h2", "raw_text": "Nội dung khác nhưng trùng sample_id"},
                ],
                "val": [],
                "test": [],
            }
        )

    # 4. Rò rỉ khóa nhóm qua danh sách group_ids (dù group_id chính khác nhau)
    with pytest.raises(RuntimeError, match="group_id_overlap"):
        verify_no_data_leakage(
            {
                "train": [
                    {
                        **base,
                        "group_id": "group_id:g1",
                        "group_ids": ["group_id:g1", "post_id:p1"],
                    }
                ],
                "val": [
                    {
                        "sample_id": "s2",
                        "text_hash": "h2",
                        "raw_text": "Nội dung khác thuộc post_id p1",
                        "post_id": "p1",
                    }
                ],
                "test": [],
            }
        )
