#!/usr/bin/env python3
"""
Universal Release Promotion Script for Google Play Developer API.

Promotes existing release binaries (versionCodes) between tracks (e.g. internal -> beta,
beta -> production) without recompiling or re-uploading the Android App Bundle.
"""

import argparse
import json
import os
import re
import sys
from typing import Any, Dict, List, Optional


def parse_arguments() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Promote an Android release between Google Play tracks without recompilation."
    )
    parser.add_argument(
        "--package-name",
        default=os.environ.get("PACKAGE_NAME", "com.dazix.caelis"),
        help="Android Application Package Name (default: $PACKAGE_NAME or com.dazix.caelis)",
    )
    parser.add_argument(
        "--from-track",
        default=os.environ.get("FROM_TRACK"),
        required=not bool(os.environ.get("FROM_TRACK")),
        help="Source track to promote from (e.g., internal, beta, alpha)",
    )
    parser.add_argument(
        "--to-track",
        default=os.environ.get("TO_TRACK"),
        required=not bool(os.environ.get("TO_TRACK")),
        help="Destination track to promote to (e.g., beta, production)",
    )
    parser.add_argument(
        "--release-name",
        default=os.environ.get("RELEASE_NAME"),
        help="Optional custom release name for the target track (default: keep source release name)",
    )
    parser.add_argument(
        "--key-json",
        default=os.environ.get("PLAY_STORE_JSON_KEY"),
        help="Google Play Service Account JSON key content or file path (default: $PLAY_STORE_JSON_KEY)",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Simulate the promotion without committing changes to Google Play.",
    )
    parser.add_argument(
        "--expect-commit",
        help=(
            "Promote only a source release built from this commit (the `[sha]` the deploy puts in every "
            "release name). Anything else, an empty track included, is reported as `promoted=false` in "
            "$GITHUB_OUTPUT and exits 0, so the caller can build the commit itself."
        ),
    )
    return parser.parse_args()


RELEASE_NAME_COMMIT = re.compile(r"\[([0-9a-f]{7,40})\]\s*$")


def built_from(release_name: Optional[str], commit: str) -> bool:
    """
    Whether a release the deploy named `<label> [<short sha>]` was built from [commit]. A name without
    that suffix (renamed by hand in the Console, or from before the convention) answers no: promoting
    a binary nobody can trace to the tag is the mistake this check exists to prevent.
    """
    if not release_name:
        return False
    match = RELEASE_NAME_COMMIT.search(release_name.strip())
    return bool(match) and commit.strip().lower().startswith(match.group(1))


def write_output(key: str, value: str) -> None:
    path = os.environ.get("GITHUB_OUTPUT")
    if path:
        with open(path, "a", encoding="utf-8") as handle:
            handle.write(f"{key}={value}\n")


def get_credentials(key_input: Optional[str]) -> Any:
    if not key_input or not key_input.strip():
        print(
            "Error: Service account JSON key is missing. Set PLAY_STORE_JSON_KEY environment variable or pass --key-json.",
            file=sys.stderr,
        )
        sys.exit(1)

    try:
        from google.oauth2 import service_account
    except ImportError:
        print(
            "Error: 'google-auth' package is required. Install via: pip install google-auth google-api-python-client",
            file=sys.stderr,
        )
        sys.exit(1)

    scopes = ["https://www.googleapis.com/auth/androidpublisher"]

    key_input = key_input.strip()
    if key_input.startswith("{"):
        try:
            key_data = json.loads(key_input)
            return service_account.Credentials.from_service_account_info(
                key_data, scopes=scopes
            )
        except json.JSONDecodeError as err:
            print(f"Error parsing service account JSON content: {err}", file=sys.stderr)
            sys.exit(1)
    elif os.path.isfile(key_input):
        return service_account.Credentials.from_service_account_file(
            key_input, scopes=scopes
        )
    else:
        print(
            "Error: Provided key is neither valid JSON nor an existing file path.",
            file=sys.stderr,
        )
        sys.exit(1)


def promote_release(
    package_name: str,
    from_track: str,
    to_track: str,
    credentials: Any,
    release_name: Optional[str] = None,
    dry_run: bool = False,
    expect_commit: Optional[str] = None,
) -> bool:
    """True once the source release is on the target track; False only when [expect_commit] refused it."""
    try:
        from googleapiclient.discovery import build
        from googleapiclient.errors import HttpError
    except ImportError:
        print(
            "Error: 'google-api-python-client' package is required. Install via: pip install google-api-python-client",
            file=sys.stderr,
        )
        sys.exit(1)

    print(f"Connecting to Google Play Developer API for package: {package_name}...")
    service = build("androidpublisher", "v3", credentials=credentials)
    edits = service.edits()

    try:
        # Step 1: Create a new edit
        print("Creating a new Google Play edit session...")
        edit_request = edits.insert(body={}, packageName=package_name)
        edit = edit_request.execute()
        edit_id = edit["id"]
        print(f"Edit session created: ID={edit_id}")

        # Step 2: Fetch the active release(s) from source track
        print(f"Fetching active release from track '{from_track}'...")
        track_data = edits.tracks().get(
            packageName=package_name, editId=edit_id, track=from_track
        ).execute()

        releases: List[Dict[str, Any]] = track_data.get("releases", [])
        if expect_commit:
            candidate = next((r for r in releases if r.get("versionCodes")), None)
            name = candidate.get("name") if candidate else None
            if not built_from(name, expect_commit):
                print(
                    f"Not promoting: the active '{from_track}' release ({name!r}) was not built from "
                    f"{expect_commit[:7]}."
                )
                edits.delete(packageName=package_name, editId=edit_id).execute()
                return False

        if not releases:
            print(
                f"Error: No releases found in source track '{from_track}'.",
                file=sys.stderr,
            )
            edits.delete(packageName=package_name, editId=edit_id).execute()
            sys.exit(1)

        # Find the primary active release with versionCodes
        source_release: Optional[Dict[str, Any]] = None
        for release in releases:
            if release.get("versionCodes"):
                source_release = release
                break

        if not source_release:
            print(
                f"Error: No release with versionCodes found in source track '{from_track}'. Releases: {releases}",
                file=sys.stderr,
            )
            edits.delete(packageName=package_name, editId=edit_id).execute()
            sys.exit(1)

        version_codes = source_release.get("versionCodes", [])
        final_release_name = release_name or source_release.get("name")

        # The notes travel with the binary: per language, as scripts/release_notes.py computed them
        # for the source track. One override text sent to every language put English in the Czech store.
        final_release_notes = source_release.get("releaseNotes", [])

        print(
            f"Found source release: source_name='{source_release.get('name')}', versionCodes={version_codes}, status='{source_release.get('status')}'"
        )
        print(f"Target release metadata: name='{final_release_name}'")

        # Step 3: Assign versionCodes to target track with status 'completed'
        target_release: Dict[str, Any] = {
            "status": "completed",
            "versionCodes": version_codes,
        }
        if final_release_name:
            target_release["name"] = final_release_name
        if final_release_notes:
            target_release["releaseNotes"] = final_release_notes

        target_track_body = {
            "track": to_track,
            "releases": [target_release],
        }

        print(f"Updating track '{to_track}' with versionCodes {version_codes} (status: completed)...")
        edits.tracks().update(
            packageName=package_name,
            editId=edit_id,
            track=to_track,
            body=target_track_body,
        ).execute()

        # Step 4: Commit or delete (if dry-run)
        if dry_run:
            print(
                f"[DRY-RUN] Changes validated successfully. Deleting edit session {edit_id} without committing."
            )
            edits.delete(packageName=package_name, editId=edit_id).execute()
        else:
            print("Committing edit to Google Play...")
            commit_result = edits.commit(
                packageName=package_name, editId=edit_id
            ).execute()
            print(
                f"SUCCESS: Release {version_codes} ('{final_release_name}') successfully promoted from '{from_track}' to '{to_track}'! (Commit ID: {commit_result.get('id', edit_id)})"
            )
        return True

    except HttpError as err:
        print(f"Google Play API HTTP Error: {err}", file=sys.stderr)
        try:
            error_details = json.loads(err.content.decode("utf-8"))
            print(
                f"API Error Details: {json.dumps(error_details, indent=2)}",
                file=sys.stderr,
            )
        except Exception:
            pass
        sys.exit(1)
    except Exception as err:
        print(f"Unexpected error during release promotion: {err}", file=sys.stderr)
        sys.exit(1)


def main() -> None:
    args = parse_arguments()
    credentials = get_credentials(args.key_json)
    promoted = promote_release(
        package_name=args.package_name,
        from_track=args.from_track,
        to_track=args.to_track,
        credentials=credentials,
        release_name=args.release_name,
        dry_run=args.dry_run,
        expect_commit=args.expect_commit,
    )
    # A dry run promotes nothing, and a caller must not take it for a promotion and skip its own build.
    write_output("promoted", "true" if promoted and not args.dry_run else "false")


if __name__ == "__main__":
    main()
