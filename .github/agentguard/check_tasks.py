"""Check the staged development patch against its base, without running project code."""
import re
import subprocess
import sys
from datetime import date


def git(*args):
    return subprocess.check_output(["git", *args]).decode("utf-8")


def require(ok, reason):
    if not ok:
        raise SystemExit("Task handoff: " + reason)


def main(day):
    require(date.fromisoformat(day).isoformat() == day, "invalid date")
    changes = git("diff", "--cached", "--no-renames", "--name-only", "-z").split("\0")[:-1]
    if not changes:
        return
    index = "全局任务清单.md"
    require(index in changes, "update " + index)
    added = git("diff", "--cached", "--diff-filter=A", "--no-renames",
                "--name-only", "-z", "--", "task/").split("\0")[:-1]
    records = [p for p in added if re.fullmatch(r"task/" + day + r"-[^/]+\.md", p)]
    require(len(records) == 1, "add one new task/YYYY-MM-DD-topic.md for this run")
    record = records[0]
    table = git("show", ":" + index)
    require("(" + record + ")" in table, "link this task from the global list")
    text = git("show", ":" + record)
    sections = re.split(r"(?m)^## +", text)[1:]
    headings = ("本次开发目标", "本次完成内容", "任务完成情况", "测试与验证情况",
                "当前项目整体进度", "下一阶段开发计划")
    for i, heading in enumerate(headings):
        require(i < len(sections) and heading in sections[i].split("\n")[0]
                and sections[i].partition("\n")[2].strip(), "missing section " + heading)
    ids = set(re.findall(r"(?m)^\|\s*([A-Z]+[0-9]+)\s*\|", table))
    require(ids.intersection(re.findall(r"[A-Z]+[0-9]+", text)), "include a global task ID")
    for path in changes:
        if path.startswith("task/") and path not in added:
            old = git("show", "HEAD:" + path)
            require(git("show", ":" + path).startswith(old), "append to history: " + path)
    print("Task handoff OK:", record)


if __name__ == "__main__":
    main(sys.argv[1])
