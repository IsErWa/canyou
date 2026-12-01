#!/usr/bin/env python3
"""A2-10 的离线复放：把 Kotlin 探针录下的 (sql, args) 打到真实 SQLite 上复核。

SqlCheck.kt 用一个「录制会话」在内存模型上跑 SqliteSchema.initialize 与 SqliteDownloadDb，
把每条语句、每次查询的规范结果写进 steps 文件；本脚本读同一个文件，在 sqlite3 上原样重放，
最后按 Kotlin dump() 的同一格式输出终态快照。两份快照必须逐行一致。

为什么要两条腿：桌面 JVM 没有 android.database.sqlite，内存模型只能证明「分支逻辑」；
SQL 本身是否合法、迁移后真实 schema 是否与 Go 版一致，只有真 SQLite 能回答。

steps 文件格式（TAB 分隔，字符串一律 Base64(UTF-8)）：
  === <scenario>                   场景分隔
  S\\t<sql>                        种子语句，直接执行（没有对应的 Kotlin 语句）
  B / K / A                        事务开始 / 提交 / 回滚
  E\\t<sql>[\\t<arg>]…              执行
  Q\\t<sql>[\\t<arg>]…\\t<rows>      查询，<rows> 是录制端算出的规范结果，必须复现
  R\\t<msg>|-                      场景结果：应用层报错信息 / 成功

应用层的两条规则（数据库版本、保留条数）在这里**独立实现一遍**，语义照
`git show 9b79629^:internal/storage/messages.go`，不是从 Kotlin 文件里抄过来的：
反过来才能验证 Kotlin 端的判断时机与报错文案。
"""

import base64
import os
import sqlite3
import sys

NUL = "\x03"
CELL = "\x01"
ROW = "\x02"

# 与 internal/storage/messages.go 一致
CHAT_VERSION = 1
MAX_RETENTION = 10000
NEWER_DB = "数据库版本较新，请使用新版 Canyou"
RETENTION_CORRUPT = "聊天记录保留设置损坏"


def enc(text):
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def dec(text):
    return base64.b64decode(text.encode("ascii")).decode("utf-8")


def cell_text(value):
    return NUL if value is None else str(value)


def to_arg(text):
    return None if text == "-" else dec(text)


class Replay:
    """一个场景一个空库，逐条重放录制下来的语句"""

    def __init__(self, name):
        self.name = name
        self.con = sqlite3.connect(":memory:")
        self.con.isolation_level = None  # 事务边界由 B/K/A 显式控制
        self.cur = self.con.cursor()
        self.depth = 0
        self.broken = False
        self.error = None
        self.queries = 0

    def fail(self, message):
        raise SystemExit("[{}] {}".format(self.name, message))

    def run(self, sql, args):
        if args:
            return self.cur.execute(sql, args).fetchall()
        return self.cur.execute(sql).fetchall()

    def handle(self, line):
        kind = line[0]
        if kind == "S":
            self.cur.execute(dec(line.split("\t")[1]))
            return
        if kind == "B":
            if not self.depth:
                self.cur.execute("BEGIN")
            self.depth += 1
            return
        if kind == "K":
            if not self.depth:
                self.fail("提交时没有开启事务")
            self.depth -= 1
            if not self.depth:
                if self.broken:
                    self.cur.execute("ROLLBACK")
                    self.broken = False
                else:
                    self.cur.execute("COMMIT")
            return
        if kind == "A":
            if not self.depth:
                self.fail("回滚时没有开启事务")
            if self.depth == 1:
                self.cur.execute("ROLLBACK")
            else:
                # Android 的嵌套事务回滚只做标记，由最外层统一回滚
                self.broken = True
            self.depth -= 1
            return
        if kind in ("E", "Q"):
            if self.error is not None:
                self.fail("应用层已报错，录制端却还有语句：{}".format(line))
            parts = line.split("\t")
            sql = dec(parts[1])
            if kind == "E":
                self.run(sql, [to_arg(p) for p in parts[2:]])
                return
            expected = dec(parts[-1])
            rows = self.run(sql, [to_arg(p) for p in parts[2:-1]])
            self.queries += 1
            actual = ROW.join(CELL.join(cell_text(value) for value in row) for row in rows)
            if actual != expected:
                self.fail("查询结果与录制端不一致\n  sql: {}\n  录制: {!r}\n  实测: {!r}".format(sql, expected, actual))
            self.check_rules(sql, rows)
            return
        if kind == "R":
            recorded = None if line == "R\t-" else dec(line.split("\t")[1])
            if recorded != self.error:
                self.fail("场景结果不一致：录制={!r} 复放={!r}".format(recorded, self.error))
            if self.depth:
                self.fail("场景结束时仍有 {} 层事务未关闭".format(self.depth))
            return
        self.fail("无法识别的行：{}".format(line))

    def check_rules(self, sql, rows):
        if sql == "PRAGMA user_version":
            version = int(rows[0][0]) if rows else 0
            if version > CHAT_VERSION:
                self.error = NEWER_DB
            return
        if sql.startswith("SELECT retention FROM settings"):
            value = rows[0][0] if rows else None
            if value is None or not 1 <= int(value) <= MAX_RETENTION:
                self.error = RETENTION_CORRUPT

    def dump(self):
        """与 SqlCheck.kt 的 dump() 同格式：V / T / R 三种行"""
        lines = ["V\t{}".format(self.cur.execute("PRAGMA user_version").fetchone()[0])]
        names = [
            row[0]
            for row in self.cur.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")
            if not row[0].startswith("sqlite_")
        ]
        for name in sorted(names):
            ddl = self.cur.execute(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name=?", (name,)
            ).fetchone()[0] or ""
            without_rowid = 1 if "WITHOUT ROWID" in ddl.upper() else 0
            # PRAGMA table_info：(cid, name, type, notnull, dflt_value, pk)
            cols = self.cur.execute('PRAGMA table_info("{}")'.format(name)).fetchall()
            cols_text = ";".join(
                "{}|{}|{}|{}|{}".format(c[1], c[2], c[3], "-" if c[4] is None else c[4], c[5]) for c in cols
            )
            lines.append("T\t{}\t{}\t{}".format(name, without_rowid, cols_text))
            rows = self.cur.execute('SELECT * FROM "{}"'.format(name)).fetchall()
            for text in sorted(CELL.join(cell_text(value) for value in row) for row in rows):
                lines.append("R\t{}\t{}".format(name, text))
        return lines


def parse(path):
    scenarios = []
    with open(path, "r", encoding="utf-8") as handle:
        for raw in handle:
            line = raw.rstrip("\r\n")
            if not line:
                continue
            if line.startswith("==="):
                scenarios.append((line[4:].strip(), []))
                continue
            if line.startswith("[check]"):
                continue
            if not scenarios:
                raise SystemExit("steps 文件缺少场景头：{}".format(line))
            scenarios[-1][1].append(line)
    return scenarios


def main(argv):
    steps = argv[1] if len(argv) > 1 else os.path.join("tools", "probe", "out", "a0", "sqlsteps.txt")
    out = argv[2] if len(argv) > 2 else os.path.join("tools", "probe", "out", "a0", "python-sql.txt")
    scenarios = parse(steps)

    lines = []
    queries = 0
    for name, body in scenarios:
        replay = Replay(name)
        for line in body:
            replay.handle(line)
        lines.append("=== {}".format(name))
        lines.append("R\t" + ("-" if replay.error is None else enc(replay.error)))
        lines.extend(replay.dump())
        queries += replay.queries
        replay.con.close()

    directory = os.path.dirname(out)
    if directory:
        os.makedirs(directory, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(lines) + "\n")

    print("python 复放完成：{} 个场景，{} 次查询与录制结果一致（{}）".format(len(scenarios), queries, out))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
