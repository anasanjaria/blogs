"""Compare four ways to delete the same old rows. Usage: lab.py [strategy ...]"""
import csv, sys, threading, time
import psycopg

ROWS = 3_000_000          # rows to delete: one day, one partition
BATCHES = 100             # so 30,000 rows per batch
ARCHIVE_SECONDS = 2       # per 16 MB WAL file: the archiver manages about 8 MB/s
PEAK_SECONDS = 30         # the sudden increase in other writes
PEAK_ROWS = 10_000        # rows per insert during the peak
PEAK_INTERVAL = 0.1       # seconds from the start of one insert to the start of the next
BIG_DELETE_PEAK_AFTER = 3 # one DELETE has no "halfway" we can see, so start after 3 s

MAX_PAUSE = 900           # give up if the guards hold the job back this long, in total

MB = 1024 * 1024
# A run starts only when pg_wal is back to its normal size: max_wal_size in compose.yaml
# (256 MB) plus room for 4 more WAL files of 16 MB, because it is rarely exactly 256 MB.
QUIET_WAL = (256 + 4 * 16) * MB

# Soft limits: the job pauses.
SOFT_PG_WAL_BYTES = 512 * MB
SOFT_NOT_RECEIVED_BYTES = 64 * MB
SOFT_REPLAY_LAG_SECONDS = 5

# Hard limits: the job stops.
HARD_PG_WAL_BYTES = 2048 * MB
HARD_NOT_RECEIVED_BYTES = 512 * MB
HARD_REPLAY_LAG_SECONDS = 60

# Same order as the first three columns of HEALTH.
SOFT_LIMIT = (SOFT_PG_WAL_BYTES, SOFT_NOT_RECEIVED_BYTES, SOFT_REPLAY_LAG_SECONDS)
HARD_LIMIT = (HARD_PG_WAL_BYTES, HARD_NOT_RECEIVED_BYTES, HARD_REPLAY_LAG_SECONDS)

REPLICAS = 1              # a disconnected replica has no row, so its lag can't be seen

HEALTH = """
SELECT (SELECT sum(size) FROM pg_ls_waldir())::bigint AS pg_wal_bytes,
       coalesce(max(pg_wal_lsn_diff(pg_current_wal_lsn(), flush_lsn)), 0)::bigint AS not_received_bytes,
       coalesce(max(extract(epoch FROM replay_lag)), 0)::float AS replay_lag_seconds,
       -- a replica that is still being created (pg_basebackup) doesn't count yet
       count(*) FILTER (WHERE state = 'streaming' AND replay_lsn IS NOT NULL) AS replicas
FROM pg_stat_replication"""


def connect():
    return psycopg.connect(autocommit=True)


def one(conn, sql):
    return conn.execute(sql).fetchone()


def set_archive_command(conn, command):
    conn.execute(f"ALTER SYSTEM SET archive_command = '{command}'")
    conn.execute("SELECT pg_reload_conf()")
    time.sleep(1)
    active = one(conn, "SHOW archive_command")[0]
    assert active == command, f"archive_command is still {active!r}"


def prepare(conn):
    """Same data and a quiet system before every run."""
    set_archive_command(conn, "true")
    conn.execute("DROP TABLE IF EXISTS events, other_writes")
    conn.execute("CREATE TABLE events (time timestamptz NOT NULL, id bigint, payload text) PARTITION BY RANGE (time)")
    conn.execute("CREATE INDEX ON events (time)")
    # Autovacuum off, so that it can't start in one run and not in another.
    for name, start, end in (("events_old", "2026-01-01", "2026-01-02"), ("events_new", "2026-01-02", "2026-01-03")):
        conn.execute(f"""CREATE TABLE {name} PARTITION OF events
            FOR VALUES FROM ('{start} 00:00+00') TO ('{end} 00:00+00') WITH (autovacuum_enabled = off)""")
    conn.execute("CREATE TABLE other_writes (id bigint, payload text) WITH (autovacuum_enabled = off)")
    for day, rows in (("2026-01-01", ROWS), ("2026-01-02", ROWS // 10)):
        conn.execute(f"""INSERT INTO events
            SELECT timestamptz '{day} 00:00+00' + i * (interval '1 day' / {rows}), i, repeat(md5(i::text), 4)
            FROM generate_series(0, {rows - 1}) i""")
    conn.execute("VACUUM (FREEZE, ANALYZE) events")
    while True:
        conn.execute("CHECKPOINT")
        wal, not_received, _, _ = one(conn, HEALTH)
        replicas = one(conn, """SELECT count(*) FROM pg_stat_replication
                                WHERE replay_lsn >= pg_current_wal_lsn() - 1024""")[0]
        if wal <= QUIET_WAL and not_received < MB and replicas >= REPLICAS:
            break
        time.sleep(1)
    set_archive_command(conn, f"sleep {ARCHIVE_SECONDS}")
    time.sleep(2)


class Run:
    def __init__(self, strategy):
        self.strategy, self.samples, self.done = strategy, [], threading.Event()
        self.start = time.monotonic()
        self.batch, self.paused = 0, 0.0
        self.peak_thread = None

    def elapsed(self):
        return time.monotonic() - self.start

    def monitor(self):
        with connect() as conn:
            while not self.done.is_set():
                self.samples.append((round(self.elapsed(), 2), *one(conn, HEALTH), self.batch))
                time.sleep(0.25)

    def steady_writes(self):
        """A busy database never stops writing. Without any writes, PostgreSQL skips its
        checkpoints, and old WAL files stay in pg_wal even when they are archived."""
        with connect() as conn:
            while not self.done.is_set():
                conn.execute("INSERT INTO other_writes SELECT i, repeat(md5(i::text), 8) FROM generate_series(1, 100) i")
                time.sleep(1)

    def start_peak(self):
        def writes():
            with connect() as conn:
                end = time.monotonic() + PEAK_SECONDS
                while time.monotonic() < end:
                    began = time.monotonic()
                    conn.execute(f"""INSERT INTO other_writes
                        SELECT i, repeat(md5(i::text), 8) FROM generate_series(1, {PEAK_ROWS}) i""")
                    # Wait for the rest of the interval, or not at all if the insert took longer.
                    took = time.monotonic() - began
                    time.sleep(max(0, PEAK_INTERVAL - took))
        self.peak_at = round(self.elapsed(), 1)
        self.peak_thread = threading.Thread(target=writes)
        self.peak_thread.start()

    # --- the strategies ---

    def wait_for_guards(self, conn):
        while True:
            *health, replicas = one(conn, HEALTH)
            if any(now >= limit for now, limit in zip(health, HARD_LIMIT)):
                raise SystemExit(f"Hard limit reached, stopping: {health}")
            if replicas >= REPLICAS and all(now < limit for now, limit in zip(health, SOFT_LIMIT)):
                return
            if self.paused >= MAX_PAUSE:
                raise SystemExit(f"Paused for {MAX_PAUSE} s, giving up: {health}, {replicas} replica(s)")
            time.sleep(1)
            self.paused += 1

    def delete_in_batches(self, conn, before_each):
        for n in range(BATCHES):
            before_each(conn)
            if n == BATCHES // 2:
                self.start_peak()
            conn.execute(f"""DELETE FROM events
                WHERE time >= timestamptz '2026-01-01 00:00+00' + {n} * (interval '1 day' / {BATCHES})
                  AND time <  timestamptz '2026-01-01 00:00+00' + {n + 1} * (interval '1 day' / {BATCHES})""")
            self.batch = n + 1

    def delete(self, conn):
        if self.strategy == "one-delete":
            timer = threading.Timer(BIG_DELETE_PEAK_AFTER, self.start_peak)
            timer.start()
            conn.execute("DELETE FROM events WHERE time < '2026-01-02 00:00+00'")
            self.finished = self.elapsed()
            timer.join()
        elif self.strategy == "batches":
            self.delete_in_batches(conn, lambda c: None)
        elif self.strategy == "batches-guards":
            self.delete_in_batches(conn, self.wait_for_guards)
        elif self.strategy == "drop-partition":
            self.start_peak()
            conn.execute("DROP TABLE events_old")

    def execute(self):
        with connect() as conn:
            prepare(conn)
            lsn = one(conn, "SELECT pg_current_wal_lsn()")[0]
            self.start = time.monotonic()
            monitor = threading.Thread(target=self.monitor)
            monitor.start()
            steady = threading.Thread(target=self.steady_writes)
            steady.start()
            try:
                self.finished = None
                self.delete(conn)
                self.finished = self.finished or self.elapsed()
            finally:
                if self.peak_thread:
                    self.peak_thread.join()
                time.sleep(2)
                self.done.set()
                monitor.join()
                steady.join()
            total_wal = one(conn, f"SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), '{lsn}')")[0]
            left = one(conn, "SELECT count(*) FROM events WHERE time < '2026-01-02 00:00+00'")[0]
            assert left == 0, f"{left} old rows left"
        with open(f"/results/{self.strategy}.csv", "w", newline="") as f:
            out = csv.writer(f)
            out.writerow(["seconds", "pg_wal_bytes", "not_received_bytes", "replay_lag_seconds", "replicas", "batches_done"])
            out.writerows(self.samples)
        return {
            "strategy": self.strategy,
            "delete_seconds": round(self.finished, 1),
            "paused_seconds": round(self.paused),
            "peak_started_at": self.peak_at,
            "start_pg_wal_mb": round(self.samples[0][1] / MB),
            "peak_pg_wal_mb": round(max(s[1] for s in self.samples) / MB),
            **({"batches_during_peak": max(s[5] for s in self.samples if s[0] <= self.peak_at + PEAK_SECONDS) - BATCHES // 2}
               if self.strategy.startswith("batches") else {}),
            "peak_replay_lag_s": round(max(s[3] for s in self.samples), 2),
            "total_wal_mb": round(total_wal / MB),
        }


STRATEGIES = ["one-delete", "batches", "batches-guards", "drop-partition"]
if __name__ == "__main__":
    for strategy in sys.argv[1:] or STRATEGIES:
        print(Run(strategy).execute())
