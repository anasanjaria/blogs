# Large DELETEs in PostgreSQL and WAL

Removes the same 3 million old rows in four ways, and measures how far `pg_wal/` grows on the leader:

| Strategy | What it does |
|---|---|
| `one-delete` | One big `DELETE` |
| `batches` | 100 batches at full speed |
| `batches-guards` | 100 batches. Before each one, it checks WAL disk usage, replication lag and replay lag: pause at a soft limit or when a replica is missing, stop at a hard limit |
| `drop-partition` | `DROP TABLE` on the partition that holds the old rows |

## Run it

You need Docker with Compose and about 8 GB of free memory.

```bash
docker compose up -d leader replica
docker compose run --rm --build lab                  # all four, about 8 minutes
docker compose run --rm --build lab batches-guards   # or only one
docker compose --profile run down -v                 # clean up
```

Each run prints one line. The samples (4 per second) are in `results/<strategy>.csv`.
The limits, the batch size and the archive speed are at the top of `lab.py`.

## My results

PostgreSQL 18.7, 2027-01-02:

| Strategy | Time to delete | Peak `pg_wal` | WAL written, with the other writes |
|---|---|---|---|
| `one-delete` | 2.3 s | 1,408 MB | 1,623 MB |
| `batches` | 2.6 s | 1,424 MB | 1,622 MB |
| `batches-guards` | 159.9 s | 1,232 MB | 1,627 MB |
| `drop-partition` | 0.1 s | 752 MB | 943 MB |

## What is simplified

- Both databases run in memory. Compare the runs with each other; the numbers are not a benchmark.
- The archiver is slow on purpose: `archive_command` is `sleep 2`. **Nothing is really archived.**
- Other writes increase for 30 seconds: halfway through the batches, after 3 seconds for `one-delete`, and at the start for `drop-partition`.
- A small, steady stream of other writes always runs. Without any writes, PostgreSQL skips its checkpoints, so `pg_wal/` doesn't shrink, and the job gives up after 15 minutes (`MAX_PAUSE`).
- Checkpoints are frequent (`checkpoint_timeout=30s`, `max_wal_size=256MB`) to keep the runs short. The defaults are 5 minutes and 1 GB; don't copy these values to production.
- Each result is from a single run.
- There is no replication slot, and autovacuum is off for the test tables, so the extra WAL from `VACUUM` is not in the numbers.
- The replica keeps up in every run, so the two lag checks never trigger here.
