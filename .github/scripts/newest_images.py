"""Picks the emulator images worth testing from the output of "sdkmanager --list" on stdin.

Prints the newest final image and, if there is one for a later Android, the newest beta, one per line:
PACKAGE REVISION
"""
import re
import sys

IMAGE = re.compile(
    r"^\s*(system-images;android-(\d+)(?:\.(\d+))?(?:-beta(\d+))?;google_apis(_ps16k)?;x86_64)\s*\|\s*(\d+)", re.M)


def newest(listing):
    final, beta = [], []
    for package, major, minor, number, large_pages, revision in IMAGE.findall(listing):
        # With 4 KB pages where both exist, as on most devices. Betas come with 16 KB only.
        rank = (int(major), int(minor or 0)), int(number or 0), not large_pages, int(revision)
        (beta if number else final).append((rank, package, revision))
    if not final:
        raise SystemExit("no image found, has the format of the list changed?")
    picked = [max(final)]
    if beta and max(beta)[0][0] > picked[0][0][0]:
        picked.append(max(beta))
    return [f"{package} {revision}" for _, package, revision in picked]


if __name__ == "__main__":
    print("\n".join(newest(sys.stdin.read())))
