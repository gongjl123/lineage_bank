from pathlib import Path
from shutil import which
import subprocess


if __name__ == '__main__':
    subprocess.run([which('mvn'), '-pl', 'val-start', '-am', 'test',
                    '-Dtest=LineageImportHistoryGaussTest#testBulkReassignmentUpdatesAllSharedHistoryRows',
                    '-Dsurefire.failIfNoSpecifiedTests=false'], cwd=Path(__file__).resolve().parents[2], check=True)
