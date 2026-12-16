# HikariCP Timeout Demo

A small demonstration project that explains **how and why connection timeouts happen in HikariCP**, using Scala and PostgreSQL.

This repo focuses on *real-world failure patterns* you’re likely to see in production systems.

## What this project demonstrates

The examples cover common scenarios that lead to HikariCP timeouts:

- ⏳ Connection timeouts caused by **non-database work holding a connection**
- 🐢 Connection starvation caused by **slow or long-running queries**
- 🚦 **More threads than connections**, and what changes when both pools have the same size
- 🛑 **A limit on the task queue**, so extra work is rejected right away instead of waiting
- 🧵 How pool size, execution model, and workload interact under pressure

The goal is not to tune HikariCP blindly, but to understand **what’s actually blocking connections**.

## Prerequisites

- PostgreSQL running on `localhost:5432`

You can start a local database using Docker:

```bash
docker compose up -d
```

## Related content

If you want a deeper explanation of the concepts shown here, check out:

[Understanding HikariCP Connection Timeout | 3 Real-World Examples Explained](https://youtu.be/YzVdaoJEnRk)

✍️ Blog post

- [HikariCP "Connection is not available"](https://anasanjaria.substack.com/p/hikaricp-connection-is-not-available)

## Running the project

Tested with JDK 8 and JDK 25.

Run the test suite to reproduce the scenarios:

```bash
sbt test
```

- `HikariCPDemoSpec`: a slow query, and non-database work holding a connection
- `HikariCPDemo1Spec`: more threads than connections, as many threads as connections, and a limit on the task queue
