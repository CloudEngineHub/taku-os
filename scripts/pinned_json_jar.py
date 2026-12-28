#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Prints the path of the pinned org.json jar that host tests compile against, fetching it once.

The jar lives at TAKU_TEST_JSON_JAR or out/ime-replies-host/json-20240303.jar (the path CI caches);
a missing or altered file is downloaded again with retries and checked against its SHA-256.
"""
import hashlib
import os
import pathlib
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / 'scripts'))
from download_retry import download  # noqa: E402

URL = 'https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar'
DIGEST = '3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed'


def ensure(path: pathlib.Path, url: str = URL, digest: str = DIGEST) -> pathlib.Path:
    """The pinned file at path, downloaded if missing or altered. Checks run side by side and
    may all find the cache cold, so each writes its own temporary file in the destination
    directory and atomically replaces path with it; a concurrent writer leaves identical bytes."""
    if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest() == digest:
        return path
    data = download(url)
    if hashlib.sha256(data).hexdigest() != digest:
        sys.exit(f'{path.name} does not match its pinned SHA-256')
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=f'.{path.name}.', suffix='.part', dir=path.parent)
    try:
        with os.fdopen(fd, 'wb') as out:
            out.write(data)
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
    return path


def main() -> None:
    print(ensure(pathlib.Path(os.environ.get('TAKU_TEST_JSON_JAR') or ROOT / 'out/ime-replies-host/json-20240303.jar')))


if __name__ == '__main__':
    main()
