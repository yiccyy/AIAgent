from __future__ import annotations

"""服务入口定位评测 Case 的静态校验。"""

import json
from collections import Counter
from pathlib import Path


ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = ROOT.parent.parent
CASE_FILE = ROOT / "cases.json"
MANIFEST_FILE = ROOT / "case_manifest.json"
VALID_SPLITS = {"development", "test"}
VALID_MODES = {"PROBLEM"}


def main() -> None:
    cases = _load_cases()
    errors = _validate_cases(cases)
    errors.extend(_validate_manifest(cases))
    if errors:
        details = "\n".join(f"- {error}" for error in errors)
        raise SystemExit(f"服务入口定位 Case 校验失败，共 {len(errors)} 项：\n{details}")
    print(f"校验通过：{len(cases)} 个候选 Case")
    print(f"split：{dict(Counter(case['split'] for case in cases))}")


def _load_cases() -> list[dict]:
    payload = json.loads(CASE_FILE.read_text(encoding="utf-8"))
    cases = payload.get("cases") if isinstance(payload, dict) else None
    if not isinstance(cases, list) or not cases:
        raise ValueError("cases.json 必须包含非空 cases 数组")
    return cases


def _validate_cases(cases: list[dict]) -> list[str]:
    errors: list[str] = []
    required = {
        "case_id",
        "title",
        "split",
        "mode",
        "user_input",
        "target_entry_service",
    }
    ids: set[str] = set()
    for case in cases:
        case_id = str(case.get("case_id", "<missing>"))
        missing = sorted(required - case.keys())
        if missing:
            errors.append(f"{case_id}: 缺少字段 {missing}")
            continue
        if case_id in ids:
            errors.append(f"{case_id}: case_id 重复")
        ids.add(case_id)
        errors.extend(_validate_one(case))
    errors.extend(_validate_distribution(cases))
    return errors


def _validate_one(case: dict) -> list[str]:
    errors: list[str] = []
    case_id = str(case["case_id"])
    title = case.get("title")
    raw_user_input = case.get("user_input")
    target = str(case["target_entry_service"]).strip()
    user_input = str(raw_user_input).strip().casefold()
    if not isinstance(title, str) or not title.strip():
        errors.append(f"{case_id}: title 必须是非空字符串")
    if not isinstance(raw_user_input, str) or not raw_user_input.strip():
        errors.append(f"{case_id}: user_input 必须是非空字符串")
    if case["split"] not in VALID_SPLITS:
        errors.append(f"{case_id}: split 不支持 {case['split']}")
    if case["mode"] not in VALID_MODES:
        errors.append(f"{case_id}: mode 必须为 PROBLEM")
    if not target:
        errors.append(f"{case_id}: target_entry_service 不能为空")
    if target.casefold() in user_input:
        errors.append(f"{case_id}: 用户问题暴露了目标入口服务")
    clues = case.get("clues", [])
    if not isinstance(clues, list) or len(clues) > 10:
        errors.append(f"{case_id}: clues 必须是最多 10 项的字符串数组")
    elif any(not isinstance(clue, str) or len(clue) > 200 for clue in clues):
        errors.append(f"{case_id}: clues 每项必须是长度不超过 200 的字符串")
    return errors


def _validate_manifest(cases: list[dict]) -> list[str]:
    """校验评测清单，防止 Case 文件扩展后仍沿用旧批次统计。"""

    try:
        manifest = json.loads(MANIFEST_FILE.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exception:
        return [f"case_manifest.json 无法读取：{exception}"]
    if not isinstance(manifest, dict):
        return ["case_manifest.json 必须是 JSON 对象"]

    errors: list[str] = []
    expected_case_file = Path(str(manifest.get("case_file", "")))
    if PROJECT_ROOT / expected_case_file != CASE_FILE:
        errors.append(f"case_manifest.json 的 case_file 必须指向 {CASE_FILE.relative_to(PROJECT_ROOT)}")
    if manifest.get("case_count") != len(cases):
        errors.append(f"case_manifest.json 的 case_count 必须为 {len(cases)}")
    expected_split = dict(Counter(str(case.get("split")) for case in cases))
    if manifest.get("split") != expected_split:
        errors.append(f"case_manifest.json 的 split 必须为 {expected_split}")
    report_path = manifest.get("latest_run_report")
    if report_path and not (PROJECT_ROOT / Path(str(report_path))).is_file():
        errors.append(f"case_manifest.json 的 latest_run_report 不存在：{report_path}")
    return errors


def _validate_distribution(cases: list[dict]) -> list[str]:
    actual = dict(Counter(str(case.get("split")) for case in cases))
    if set(actual) <= {"development"}:
        return []
    return [f"首批收集 Case 只能先放入 development，实际为 {actual}"]


if __name__ == "__main__":
    main()
