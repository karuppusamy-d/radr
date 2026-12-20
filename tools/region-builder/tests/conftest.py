import shutil
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

FIXTURES = ROOT / "tests" / "fixtures"

requires_osmium = pytest.mark.skipif(shutil.which("osmium") is None, reason="osmium-tool not installed (run tests in the image)")
