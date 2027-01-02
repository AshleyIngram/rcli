"""Posts before and after images of the demos' terminal output on a pull request.

Usage: comment_terminal_previews.py <dir with before/*.png and after/*.png that differ>

The images come from a build of the pull request's code, so they are untrusted: only plain PNG files
with a demo's kind of name are used. They are committed to the `terminal-previews` branch, which
comments link to by commit, so that an older comment keeps its images.
"""

import json
import os
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import quote

MARKER = "<!-- rcli-terminal-previews -->"
BRANCH = "terminal-previews"
IMAGE_NAME = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+)*\.png")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
MAX_IMAGE_BYTES = 250_000
MAX_DEMOS = 40

BOT = (
    "-c",
    "user.name=github-actions[bot]",
    "-c",
    "user.email=41898282+github-actions[bot]@users.noreply.github.com",
)

REPO = os.environ["GITHUB_REPOSITORY"]
COMMENT_AUTHOR = os.environ.get("COMMENT_AUTHOR", "github-actions[bot]")


def api(path, method="GET", body=None, check=True):
    command = ["gh", "api", "-X", method, f"repos/{REPO}/{path}"]
    if body is not None:
        command += ["--input", "-"]
    result = subprocess.run(
        command, input=json.dumps(body) if body else None, capture_output=True, text=True
    )
    if result.returncode != 0:
        if check:
            sys.exit(f"{method} {path} failed: {result.stderr.strip()}")
        return None
    return json.loads(result.stdout)


def find_pull_request():
    """The open pull request whose head is the commit that was rendered, or None."""
    head = quote(f"{os.environ['HEAD_OWNER']}:{os.environ['HEAD_BRANCH']}", safe="")
    for pull in api(f"pulls?state=open&base=main&head={head}"):
        if pull["head"]["sha"] == os.environ["HEAD_SHA"]:
            return pull["number"]
    return None


def read_images(directory):
    images = {}
    if directory.is_symlink():
        sys.exit(f"Unexpected link: {directory.name!r}")
    if not directory.is_dir():
        return images
    for file in sorted(directory.iterdir()):
        if not IMAGE_NAME.fullmatch(file.name) or file.is_symlink() or not file.is_file():
            sys.exit(f"Unexpected file: {file.name!r}")
        if file.stat().st_size > MAX_IMAGE_BYTES:
            sys.exit(f"{file.name} is too large")
        data = file.read_bytes()
        if not data.startswith(PNG_SIGNATURE):
            sys.exit(f"{file.name} is not a PNG")
        images[file.stem] = data
    return images


def git(*args, data=None, check=True):
    result = subprocess.run(["git", *args], input=data, capture_output=True)
    if check and result.returncode != 0:
        sys.exit(f"git {args[0]} failed: {result.stderr.decode().strip()}")
    return result.stdout.decode().strip() if result.returncode == 0 else None


def commit_images(sides, message):
    """Commits [sides], a map of folder to images, as the branch's whole content."""
    folders = []
    for side, images in sides.items():
        entries = [
            f"100644 blob {git('hash-object', '-w', '--stdin', data=data)}\t{demo}.png\n"
            for demo, data in images.items()
        ]
        if entries:
            tree = git("mktree", data="".join(entries).encode())
            folders.append(f"040000 tree {tree}\t{side}\n")
    root = git("mktree", data="".join(folders).encode())
    for _ in range(5):
        # Fails only while the branch doesn't exist yet.
        exists = git("fetch", "--depth=1", "origin", f"refs/heads/{BRANCH}", check=False)
        parent = [] if exists is None else ["-p", git("rev-parse", "FETCH_HEAD")]
        commit = git(*BOT, "commit-tree", root, *parent, "-m", message)
        # Fails when another pull request's run moved the branch first.
        if git("push", "origin", f"{commit}:refs/heads/{BRANCH}", check=False) is not None:
            return commit
    sys.exit(f"Could not update the {BRANCH} branch")


def comment_body(before, after, demos, commit):
    head = os.environ["HEAD_SHA"][:7]
    lines = [MARKER, "### Terminal previews", ""]
    if not demos:
        lines.append(f"No demo looks different in the terminal in {head}.")
        return "\n".join(lines)

    def image(side, images, demo, missing):
        if demo not in images:
            return missing
        url = f"https://raw.githubusercontent.com/{REPO}/{commit}/{side}/{demo}.png"
        return f'<a href="{url}"><img src="{url}" width="400" alt="{demo}, {side}"></a>'

    count = "1 demo looks" if len(demos) == 1 else f"{len(demos)} demos look"
    lines += [f"{count} different in the terminal in {head}.", ""]
    for demo in demos[:MAX_DEMOS]:
        lines += [
            f"**{demo}**",
            "",
            "| Before | After |",
            "| --- | --- |",
            f"| {image('before', before, demo, '*new*')} | {image('after', after, demo, '*removed*')} |",
            "",
        ]
    if len(demos) > MAX_DEMOS:
        lines.append(f"{len(demos) - MAX_DEMOS} more are in the workflow run's artifact.")
    return "\n".join(lines)


def find_comment(number):
    page = 1
    while comments := api(f"issues/{number}/comments?per_page=100&page={page}"):
        for comment in comments:
            if comment["user"]["login"] == COMMENT_AUTHOR and MARKER in comment["body"]:
                return comment["id"]
        page += 1
    return None


def main():
    root = Path(sys.argv[1])
    number = find_pull_request()
    if number is None:
        print("No open pull request has this commit as its head; nothing to do.")
        return
    before, after = read_images(root / "before"), read_images(root / "after")
    demos = sorted(before.keys() | after.keys())
    existing = find_comment(number)
    if not demos and existing is None:
        print("Nothing changed, and there is no comment to update.")
        return
    commit = None
    if demos:
        shown = set(demos[:MAX_DEMOS])
        sides = {
            side: {demo: data for demo, data in images.items() if demo in shown}
            for side, images in (("before", before), ("after", after))
        }
        commit = commit_images(sides, f"Terminal previews of #{number}")
    body = {"body": comment_body(before, after, demos, commit)}
    if existing:
        api(f"issues/comments/{existing}", "PATCH", body)
    else:
        api(f"issues/{number}/comments", "POST", body)


if __name__ == "__main__":
    main()
