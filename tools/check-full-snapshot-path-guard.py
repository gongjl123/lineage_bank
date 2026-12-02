"""Regression checks for the NTFS delete-pending race observed in WAL monitoring."""
import importlib.util
from pathlib import Path, PureWindowsPath

spec = importlib.util.spec_from_file_location("monitor", Path(__file__).with_name("check-full-snapshot-memory.py"))
monitor = importlib.util.module_from_spec(spec)
spec.loader.exec_module(monitor)


class Parent:
    def __init__(self, path):
        self.path = PureWindowsPath(path)

    def resolve(self):
        return self.path


class Candidate:
    def __init__(self, parent, resolved, original="F:/proof/run/test.sqlite3-wal"):
        self.parent = Parent(parent)
        self.resolved = PureWindowsPath(resolved)
        self.original = original

    def resolve(self):
        return self.resolved

    def __str__(self):
        return self.original


def main():
    root = PureWindowsPath("F:/proof/run")
    cases = [
        ("owned", "F:/proof/run", "F:/proof/run/test.sqlite3-wal", True),
        ("owned extended path", "F:/proof/run", r"\\?\F:\proof\run\test.sqlite3-wal", True),
        ("owned extended parent", r"\\?\F:\proof\run", r"\\?\F:\proof\run\test.sqlite3-wal", True),
        ("deleted WAL", "F:/proof/run", r"\\?\F:\$Extend\$Deleted\1234", False),
        ("deleted spool", "F:/proof/run/work/structured", r"\\?\F:\$Extend\$Deleted\5678", False),
        ("deleted parent", r"\\?\F:\$Extend\$Deleted\1234", r"\\?\F:\$Extend\$Deleted\5678", False),
        ("outside file", "F:/proof/run", "F:/other/database", None),
        ("other volume", "F:/proof/run", r"\\?\G:\$Extend\$Deleted\1234", None),
        ("redirected parent", "F:/outside", "F:/proof/run/test.sqlite3-wal", None),
        ("ordinary outside directory", "F:/proof/run", "F:/other/$Extend/$Deleted/1234", None),
    ]
    for name, parent, resolved, expected in cases:
        try:
            actual = monitor.owned_flush_candidate(Candidate(parent, resolved), root)
        except ValueError:
            actual = None
        assert actual is expected, (name, actual, expected)
    try:
        monitor.owned_flush_candidate(Candidate("F:/proof/run", "F:/proof/run/test.sqlite3-wal", "F:/outside/file"), root)
    except ValueError:
        pass
    else:
        raise AssertionError("A lexical path outside the owned root was accepted")
    assert monitor.canonical_windows_path(r"\\?\UNC\server\share\owned") == PureWindowsPath(r"\\server\share\owned")
    print("Path guard checks passed: 12")


if __name__ == "__main__":
    main()
