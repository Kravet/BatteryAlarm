#!/usr/bin/env python3
"""Select the exact debug APKs named by the current Gradle output metadata."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

APP_ID = "com.kravets.batteryalarm"
APP_METADATA = Path("app/build/outputs/apk/debug/output-metadata.json")
TEST_METADATA = Path("app/build/outputs/apk/androidTest/debug/output-metadata.json")


class SelectionError(Exception):
    """The expected APK cannot be proven from Gradle's output metadata."""


def load_metadata(path: Path) -> dict[str, Any]:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError as error:
        raise SelectionError(f"Gradle output metadata is missing: {path}") from error
    except (OSError, json.JSONDecodeError) as error:
        raise SelectionError(f"Could not read Gradle output metadata {path}: {error}") from error
    if not isinstance(data, dict):
        raise SelectionError(f"Gradle output metadata is not an object: {path}")
    artifact_type = data.get("artifactType")
    if not isinstance(artifact_type, dict) or artifact_type.get("type") != "APK":
        raise SelectionError(f"Gradle metadata is not for APK output: {path}")
    return data


def resolve_output(root: Path, metadata_path: Path, *, variant: str,
                   expected_application_id: str | None,
                   expected_filename: str | None = None,
                   app_filename_from_version: bool = False) -> Path:
    metadata_file = root / metadata_path
    data = load_metadata(metadata_file)
    if data.get("variantName") != variant:
        raise SelectionError(
            f"Expected {variant} APK metadata at {metadata_file}, got "
            f"{data.get('variantName')!r}"
        )
    if expected_application_id is not None and data.get("applicationId") != expected_application_id:
        raise SelectionError(
            f"Expected application ID {expected_application_id!r} in {metadata_file}, "
            f"got {data.get('applicationId')!r}"
        )

    elements = data.get("elements")
    if not isinstance(elements, list) or len(elements) != 1 or not isinstance(elements[0], dict):
        raise SelectionError(f"Expected exactly one APK output in {metadata_file}")
    element = elements[0]
    if element.get("type") != "SINGLE" or element.get("filters") != []:
        raise SelectionError(f"Expected one unfiltered APK output in {metadata_file}")
    output_name = element.get("outputFile")
    if not isinstance(output_name, str) or not output_name or Path(output_name).name != output_name:
        raise SelectionError(f"Invalid APK outputFile in {metadata_file}: {output_name!r}")

    if app_filename_from_version:
        version_name = elements[0].get("versionName")
        if not isinstance(version_name, str) or not version_name:
            raise SelectionError(f"Missing versionName in {metadata_file}")
        expected_filename = f"BatteryAlarm-{version_name}-debug.apk"
    if expected_filename is not None and output_name != expected_filename:
        raise SelectionError(
            f"Unexpected APK filename in {metadata_file}: expected {expected_filename!r}, "
            f"got {output_name!r}"
        )

    output_path = metadata_file.parent / output_name
    if not output_path.is_file():
        raise SelectionError(f"Gradle metadata points to a missing APK: {output_path}")
    return output_path.resolve()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("artifact", choices=("app", "android-test"))
    parser.add_argument("--root", type=Path, default=Path.cwd(),
                        help="project root containing app/build/outputs (default: cwd)")
    args = parser.parse_args()
    root = args.root.resolve()

    try:
        if args.artifact == "app":
            path = resolve_output(
                root,
                APP_METADATA,
                variant="debug",
                expected_application_id=APP_ID,
                app_filename_from_version=True,
            )
        else:
            path = resolve_output(
                root,
                TEST_METADATA,
                variant="debugAndroidTest",
                expected_application_id=f"{APP_ID}.test",
                expected_filename="app-debug-androidTest.apk",
            )
    except SelectionError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1

    print(path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
