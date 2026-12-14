#!/usr/bin/env python3
"""
VYOMYN AI Policy Guard (B1, Offline-First, No Cloud AI, No Destructive Room Migrations).
Performs Kotlin-syntax-aware stripping of comments and string literals before checking
for prohibited Room destructive migration invocations so explanatory comments do not
trigger false positives while real calls always fail CI.
"""

from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]

PROHIBITED_MIGRATION_CALL = re.compile(
    r"\bfallbackToDestructiveMigration(?:OnDowngrade|From)?\s*\("
)
PROHIBITED_AI_DEP = re.compile(
    r"(firebase-ai|generativeai|com\.google\.ai|groq|openai|anthropic)",
    re.IGNORECASE,
)


def strip_kotlin_comments_and_strings(source: str) -> str:
    """Strips Kotlin // comments, nested /* */ comments, and string/char literals."""
    out: list[str] = []
    i = 0
    n = len(source)
    block_depth = 0
    in_line_comment = False
    in_triple_string = False
    in_string = False
    in_char = False

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""
        tri = source[i : i + 3]

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                out.append("\n")
            i += 1
            continue

        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                i += 2
                out.append(" ")
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_triple_string:
            if tri == '"""':
                in_triple_string = False
                i += 3
                out.append('""')
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_string:
            if ch == "\\":
                i += 2
            elif ch == '"':
                in_string = False
                i += 1
                out.append('""')
            else:
                i += 1
            continue

        if in_char:
            if ch == "\\":
                i += 2
            elif ch == "'":
                in_char = False
                i += 1
                out.append("''")
            else:
                i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            block_depth = 1
            i += 2
            continue
        if tri == '"""':
            in_triple_string = True
            i += 3
            continue
        if ch == '"':
            in_string = True
            i += 1
            continue
        if ch == "'":
            in_char = True
            i += 1
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def find_destructive_migration_invocations(source: str) -> list[int]:
    """Returns 1-based line numbers containing real destructive migration invocations."""
    cleaned = strip_kotlin_comments_and_strings(source)
    hits: list[int] = []
    for match in PROHIBITED_MIGRATION_CALL.finditer(cleaned):
        line_no = cleaned.count("\n", 0, match.start()) + 1
        hits.append(line_no)
    return hits


def prohibited_ai_dependency(line: str) -> bool:
    # Exact pinned local runtimes only. Cloud SDKs and unreviewed versions stay forbidden.
    return bool(PROHIBITED_AI_DEP.search(line)) and line.strip() not in {
        'debugImplementation("com.google.ai.edge.litert:litert:2.4.1")',
        'implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")',
    }


def declares_internet(source: str) -> bool:
    android_name = '{http://schemas.android.com/apk/res/android}name'
    tools_node = '{http://schemas.android.com/tools}node'
    root = ET.fromstring(source)
    return any(
        node.tag in ('uses-permission', 'uses-permission-sdk-23', 'uses-permission-sdk-m')
        and node.get(android_name) == 'android.permission.INTERNET'
        and not (node.tag == 'uses-permission' and node.get(tools_node) == 'remove')
        for node in root.iter()
    )


def run_self_tests() -> None:
    assert not prohibited_ai_dependency('debugImplementation("com.google.ai.edge.litert:litert:2.4.1")')
    assert prohibited_ai_dependency('implementation("com.google.ai.edge.litert:litert:2.4.1")')
    assert prohibited_ai_dependency('debugImplementation("com.google.ai.client:generativeai:1")')
    assert not prohibited_ai_dependency('implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")')
    assert prohibited_ai_dependency('implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.2")')
    assert prohibited_ai_dependency('implementation("com.google.ai.client:generativeai:1")')
    ns = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools">'
    assert not declares_internet(ns + '<uses-permission android:name="android.permission.INTERNET" tools:node="remove"/></manifest>')
    assert declares_internet(ns + '<uses-permission android:name="android.permission.INTERNET"/></manifest>')
    assert declares_internet(ns + '<uses-permission android:name="android.permission.INTERNET" tools:node="replace"/></manifest>')
    assert declares_internet(ns + '<uses-permission-sdk-23 android:name="android.permission.INTERNET"/></manifest>')
    negative_fixtures = [
        "// Never call fallbackToDestructiveMigration() in production\nval x = 1",
        "/* nested /* comment fallbackToDestructiveMigrationOnDowngrade() */ still comment */\nval y = 2",
        'val doc = "Do not use fallbackToDestructiveMigration(true)"\n',
        'val raw = """fallbackToDestructiveMigrationFrom(1, 2)"""\n',
    ]
    for fixture in negative_fixtures:
        assert not find_destructive_migration_invocations(fixture), f"False positive on: {fixture}"

    positive_fixtures = [
        "Room.databaseBuilder(ctx, Db::class.java, \"a\").fallbackToDestructiveMigration().build()",
        "builder.fallbackToDestructiveMigration(dropAllTables = true)",
        "builder.fallbackToDestructiveMigrationOnDowngrade()",
        "builder.fallbackToDestructiveMigrationFrom(1, 2)",
        "// comment\nbuilder\n  .fallbackToDestructiveMigration()",
    ]
    for fixture in positive_fixtures:
        assert find_destructive_migration_invocations(fixture), f"Missed real call in: {fixture}"
    print("Policy guard self-tests PASSED (negative & positive fixtures verified).")


def run_repo_checks() -> int:
    errors: list[str] = []

    # 1. Check Kotlin main sources for real destructive Room migration invocations
    main_src = ROOT / "app" / "src" / "main"
    for kt_file in sorted(main_src.rglob("*.kt")):
        text = kt_file.read_text(encoding="utf-8")
        lines = find_destructive_migration_invocations(text)
        for line_no in lines:
            errors.append(f"Destructive Room migration invocation at {kt_file.relative_to(ROOT)}:{line_no}")

    # 2. Check Gradle dependency declarations for unauthorized cloud/3P AI SDKs
    for dep_file in [ROOT / "app" / "build.gradle.kts", ROOT / "gradle" / "libs.versions.toml"]:
        if dep_file.exists():
            for idx, line in enumerate(dep_file.read_text(encoding="utf-8").splitlines(), 1):
                stripped = line.strip()
                if stripped.startswith("//") or stripped.startswith("#"):
                    continue
                if prohibited_ai_dependency(stripped):
                    errors.append(f"Unauthorized cloud/3P AI dependency at {dep_file.relative_to(ROOT)}:{idx}")

    # 3. Check source AndroidManifest for INTERNET permission
    manifest = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
    if manifest.exists() and declares_internet(manifest.read_text(encoding="utf-8")):
        errors.append("Source AndroidManifest.xml must not declare android.permission.INTERNET")

    # 4. Check for committed signing keystores or cloud credential files
    git_dir = ROOT / ".git"
    tracked_files: set[pathlib.Path] | None = None
    if git_dir.exists():
        import subprocess
        proc = subprocess.run(
            ["git", "ls-files"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode == 0:
            tracked_files = {ROOT / line.strip() for line in proc.stdout.splitlines() if line.strip()}

    for forbidden_ext in ("*.jks", "*.keystore", "google-services.json"):
        for found in ROOT.rglob(forbidden_ext):
            if ".gradle" in found.parts or "build" in found.parts:
                continue
            rel = found.relative_to(ROOT)
            if tracked_files is not None:
                if found not in tracked_files:
                    continue
            else:
                # Platform container auto-seeds root debug.keystore before Gradle runs (never committed to git)
                if rel.as_posix() == "debug.keystore":
                    continue
            errors.append(f"Forbidden credential/keystore file committed: {rel}")

    # 5. Ensure baseline Room v1 schema JSON is present
    schema_v1 = ROOT / "app" / "schemas" / "com.vyomyn.ai.data.database.VyomynDatabase" / "1.json"
    if not schema_v1.is_file():
        errors.append(f"Baseline Room v1 schema missing: {schema_v1.relative_to(ROOT)}")

    if errors:
        for err in errors:
            print(f"POLICY ERROR: {err}", file=sys.stderr)
        return 1

    print("All VYOMYN AI static policy checks PASSED.")
    return 0


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        run_self_tests()
        sys.exit(0)
    run_self_tests()
    sys.exit(run_repo_checks())
