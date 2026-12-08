import os
import tempfile
import unittest

import app

DAY = 86400


class PointsTest(unittest.TestCase):
    def test_ramp(self):
        p = lambda elapsed, cap=3: app.current_points(10, 7 * DAY, 0, elapsed, cap)
        self.assertEqual(p(0), 0)
        self.assertEqual(p(3.5 * DAY), 5)       # half an interval -> half points
        self.assertEqual(p(7 * DAY), 10)        # exactly due -> base
        self.assertEqual(p(14 * DAY), 20)       # overdue keeps growing
        self.assertEqual(p(100 * DAY), 30)      # capped at 3x
        self.assertEqual(p(100 * DAY, cap=1), 10)
        self.assertEqual(p(-5), 0)              # clock skew never goes negative


class StoreTest(unittest.TestCase):
    def setUp(self):
        fd, self.db = tempfile.mkstemp(suffix=".db")
        os.close(fd)
        self.s = app.Store(self.db)

    def tearDown(self):
        os.unlink(self.db)

    def test_claim_resets_and_logs(self):
        slug = self.s.create_task("Empty the bins!", "", DAY, 10, 3, now=0)
        self.assertEqual(slug, "empty-the-bins")
        self.assertEqual(self.s.complete(slug, "alice", now=DAY), 10)
        self.assertEqual(self.s.complete(slug, "bob", now=DAY), 0)   # double claim gets nothing
        self.assertEqual(self.s.complete(slug, "Alice", now=DAY * 1.5), 5)
        lb = self.s.leaderboard()
        self.assertEqual((lb[0]["total"], lb[0]["n"]), (15, 2))       # names case-insensitive

    def test_slugs_unique_and_stable(self):
        a = self.s.create_task("Sweep", "", DAY, 5, 3)
        b = self.s.create_task("sweep", "", DAY, 5, 3)
        self.assertEqual((a, b), ("sweep", "sweep-2"))
        self.s.update_task(a, "Sweep the floor", "", DAY, 5, 3)
        self.assertEqual(self.s.get_task(a)["name"], "Sweep the floor")
        self.assertEqual(app.Store(self.db).unique_slug(self.s.conn(), "★★★"), "task")

    def test_escaping(self):
        slug = self.s.create_task("<script>x</script>", "", DAY, 5, 3)
        self.s.complete(slug, "<img src=x onerror=alert(1)>")
        out = app.render_index(self.s, 0) + app.render_task(self.s, self.s.get_task(slug), 0)
        self.assertNotIn("<script>x", out)
        self.assertNotIn("<img src=x", out)


if __name__ == "__main__":
    unittest.main()
