#!/usr/bin/env python3
"""Forward read-only web selections from the pinned system browser to Sidekick."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

UPSTREAM = '25e3c9a1e8f697f1658a216dfb6999f4ea279cd8'
TARGET = 'app/src/main/java/org/lineageos/jelly/webview/WebViewExt.kt'
PATCH = Path(__file__).resolve().parent / 'jelly' / 'selection.patch'
BEFORE = '566b572fed6944f51d2a931180c127b662795bc4a02e768369333a1995507bf2'
AFTER = 'c45d04ece4d914f65c21c34a05784a9c13626ddae7cff76824875210f2cec9f6'
PATCH_SHA = '4d63d36a4f9b478436c73333cdb7a39ec6df3d61001a6fc9545c389e044acc18'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def apply(source_root, results_dir, verify_only=False):
    repo = Path(source_root) / 'packages/apps/Jelly'
    target = repo / TARGET
    git = ['git', '-C', str(repo)]
    if subprocess.check_output([*git, 'rev-parse', 'HEAD'], text=True).strip() != UPSTREAM:
        raise ValueError('Jelly source revision differs from platform.xml')
    if digest(PATCH) != PATCH_SHA or target.resolve() != repo.resolve() / TARGET:
        raise ValueError('Unexpected Jelly patch or target path')
    command = [*git, 'apply', '--whitespace=error']
    if not verify_only and digest(target) == BEFORE:
        subprocess.run([*command, '--check', str(PATCH)], check=True)
        subprocess.run([*command, str(PATCH)], check=True)
    if digest(target) != AFTER:
        raise ValueError('Unexpected Jelly selection source. Preserve and inspect ' + str(target))
    subprocess.run([*command, '--reverse', '--check', str(PATCH)], check=True)
    record = {'schema': 'taku.jelly-selection/1', 'upstreamCommit': UPSTREAM,
              'patchSha256': PATCH_SHA, 'sourcePatchVerified': True}
    out = Path(results_dir)
    out.mkdir(parents=True, exist_ok=True)
    (out / 'jelly-selection.json').write_text(json.dumps(record, indent=2) + '\n')
    return record


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-root', required=True)
    parser.add_argument('--results-dir', required=True)
    parser.add_argument('--verify-only', action='store_true')
    args = parser.parse_args()
    print(json.dumps(apply(args.source_root, args.results_dir, args.verify_only)))
