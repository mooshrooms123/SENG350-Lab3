#!/usr/bin/env python3
# analyze.py
# Reads the CSV files from one benchmark run and calculates the 4 metrics from the spec.
#
#   python3 scripts/analyze.py results/50buses_run1
#
# Input (written by the programs):
#   bus_<id>.csv           one row per image a bus sent
#   bus_<id>_summary.csv   totals per bus (including GENERALINTEREST notifications received)
#   occ_archive.csv        one row per image the OCC stored
#
# Output:
#   <run folder>/summary.csv    the metrics for this run
#   results/all_runs.csv        one line per run, ready to paste into Excel for the graphs
#
# How each metric is calculated:
#   Throughput   = images stored by the OCC / test duration (first image received -> last image stored)
#   Latency      = CRITICAL images only: bus send time -> ACTION alert back at the bus (round trip),
#                  warm up images left out. Both times are taken on the bus, so clocks don't need to match.
#   Jitter       = standard deviation of those latencies (variance is also given)
#   Success rate = (images stored / images sent) x 100
#                  and ((GENERALINTEREST notifications received by all buses / number of buses)
#                       / GENERALINTEREST images sent by all buses) x 100
# Only uses standard Python, nothing to install.

import csv
import glob
import os
import statistics
import sys


def read_csv(path):
    with open(path, newline="") as f:
        return list(csv.DictReader(f))


def percentile(values, p):
    # simple percentile: the value p% of the way through the sorted list
    if not values:
        return float("nan")
    ordered = sorted(values)
    index = min(len(ordered) - 1, int(round(p / 100.0 * (len(ordered) - 1))))
    return ordered[index]


def main():
    if len(sys.argv) < 2:
        print("Usage: python3 scripts/analyze.py results/<run folder>")
        sys.exit(1)
    run = sys.argv[1].rstrip("/")

    # ---- what the buses sent ----
    summaries = []
    for path in glob.glob(os.path.join(run, "bus_*_summary.csv")):
        summaries.extend(read_csv(path))
    if not summaries:
        print("No bus_*_summary.csv files in " + run)
        sys.exit(1)

    num_buses = len(summaries)
    sent = sum(int(s["sent"]) for s in summaries)
    critical_sent = sum(int(s["criticalSent"]) for s in summaries)
    alerts_back = sum(int(s["alertsReceived"]) for s in summaries)
    gi_sent = sum(int(s["generalInterestSent"]) for s in summaries)
    gi_received = sum(int(s["generalInterestReceived"]) for s in summaries)

    # ---- latency of CRITICAL images (warm up left out) ----
    latencies = []
    ack_times = []
    for path in glob.glob(os.path.join(run, "bus_*.csv")):
        if path.endswith("_summary.csv"):
            continue
        for row in read_csv(path):
            if row["warmup"] == "true":
                continue
            if row["acked"] == "true":
                ack_times.append(float(row["ackMs"]))
            if row["tag"] == "CRITICAL" and float(row["alertMs"]) >= 0:
                latencies.append(float(row["alertMs"]))

    # ---- what the OCC stored ----
    occ_path = os.path.join(run, "occ_archive.csv")
    stored_rows = read_csv(occ_path) if os.path.exists(occ_path) else []
    # count each (bus, seq) once, in case a retry stored the same image twice
    stored = len({(r["busId"], r["seq"]) for r in stored_rows})
    if stored_rows:
        first = min(int(r["receivedMs"]) for r in stored_rows)
        last = max(int(r["storedMs"]) for r in stored_rows)
        duration = max(0.001, (last - first) / 1000.0)
    else:
        duration = float("nan")

    # ---- the 4 metrics ----
    throughput = stored / duration if stored_rows else 0.0
    lat_mean = statistics.mean(latencies) if latencies else float("nan")
    lat_median = statistics.median(latencies) if latencies else float("nan")
    jitter_sd = statistics.stdev(latencies) if len(latencies) > 1 else float("nan")
    jitter_var = statistics.variance(latencies) if len(latencies) > 1 else float("nan")
    success_archive = 100.0 * stored / sent if sent else float("nan")
    success_gi = 100.0 * (gi_received / num_buses) / gi_sent if gi_sent else float("nan")
    alert_delivery = 100.0 * alerts_back / critical_sent if critical_sent else float("nan")

    results = [
        ("buses", num_buses),
        ("images_sent", sent),
        ("images_stored", stored),
        ("duration_s", round(duration, 3)),
        ("throughput_msgs_per_s", round(throughput, 2)),
        ("critical_latency_samples", len(latencies)),
        ("critical_latency_mean_ms", round(lat_mean, 3)),
        ("critical_latency_median_ms", round(lat_median, 3)),
        ("critical_latency_p95_ms", round(percentile(latencies, 95), 3)),
        ("critical_latency_max_ms", round(max(latencies), 3) if latencies else float("nan")),
        ("jitter_stdev_ms", round(jitter_sd, 3)),
        ("jitter_variance_ms2", round(jitter_var, 3)),
        ("success_rate_archived_pct", round(success_archive, 3)),
        ("success_rate_generalinterest_pct", round(success_gi, 3)),
        ("critical_alert_delivery_pct", round(alert_delivery, 3)),
        ("ack_time_mean_ms", round(statistics.mean(ack_times), 3) if ack_times else float("nan")),
    ]

    # ---- print and save ----
    print("")
    print("Results for " + run)
    for name, value in results:
        print("  {:34s} {}".format(name, value))

    count_file = os.path.join(run, "storage_file_count.txt")
    if os.path.exists(count_file):
        with open(count_file) as f:
            print("  {:34s} {}".format("files_in_storage_folder", f.read().strip()))

    with open(os.path.join(run, "summary.csv"), "w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["metric", "value"])
        writer.writerows(results)

    # one line per run in results/all_runs.csv (header added the first time)
    all_runs = os.path.join(os.path.dirname(run) or ".", "all_runs.csv")
    new_file = not os.path.exists(all_runs)
    with open(all_runs, "a", newline="") as f:
        writer = csv.writer(f)
        if new_file:
            writer.writerow(["run"] + [name for name, _ in results])
        writer.writerow([os.path.basename(run)] + [value for _, value in results])
    print("\nSaved " + os.path.join(run, "summary.csv") + " and added a line to " + all_runs)


if __name__ == "__main__":
    main()
