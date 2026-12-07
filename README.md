# SENG 350 Final Project: PTS Need 1 (Group 11)

Real-time bus camera ingestion and notification for the Public Transport System (PTS), built with ZeroC Ice for Java.

- **OCC** = Operations Control Center
- **MVC** = Model View Controller

## What's in here

| Folder / file | Program | What it does |
|---|---|---|
| `BusSystem.ice` | (contract) | The Slice contract. Every program is built from it. |
| `broker/` | `broker.jar` | Central broker: the server registry and service locator, the bus registry with heartbeats, and the display registry |
| `occ/` | `occ.jar` | OCC central ingestion server: stores images under `./storage/<busId>/` and sends notifications |
| `bus/` | `bus.jar` | Bus simulator: one bus (video demo) or many buses in one program (benchmarks) |
| `display/` | `display.jar` | OCC operator display station: a window with a live tile for every active bus, plus CRITICAL alerts |
| `ImageGenerator.java` | | Takes a batch of screenshots for the benchmark screenshot pool |
| `scripts/` | | Start scripts, the one-command experiment runner, and the metrics calculator |

## How the patterns map to the code

**Broker pattern (direct-call variant)**

| Broker participant | Class |
|---|---|
| Client | `BusUnit` (takes the frame, picks the tag, sends it) |
| Client-side proxy | `BusCameraProxy` (registers with the broker, finds the OCC, sends heartbeats, retries) |
| Broker | `ServiceBrokerImpl` (registries, `locateServer`, heartbeat timeouts, pushes join and leave events) |
| Server-side proxy | `OCCIngestionProxy` (Ice servant that receives the unmarshaled `BusImage` and unpacks it) |
| Concrete server | `ImageArchive` (storage) and `AlertDispatcher` (notifications) |

We picked **direct-call** over forwarding for performance. The broker only hands out the OCC's proxy, and images go straight from the bus to the OCC. A forwarding broker would add a network hop to every image and turn the broker into a bottleneck.

The only address written anywhere is the broker's (port 6969). The OCC, the buses and the displays all use random ports and register themselves with the broker.

**Publish-subscribe / Observer**
- `BusAlertReceiver` is each bus's observer. GENERALINTEREST goes to every bus as "GENERALINTEREST from BUSID" (1 to all). CRITICAL goes only to the bus that sent it as "ACTION for BUSID" (1 to 1).
- The broker pushes bus and display joins and leaves to the OCC (`RegistryListener`) and to the displays. That's how the displays update in real time.

**MVC (operator display station)**
- Model: `FleetModel`
- Views: `FleetWallView` (the Swing window) and `ConsoleView` (the terminal)
- Controller: `DisplayController` (receives Ice calls from the broker and the OCC, and updates the model)

**Thread Pool**
- `Ice.ThreadPool.Server.Size` in `occ.cfg` (default 8). You can override it with `--Ice.ThreadPool.Server.Size=12`.
- The OCC also has a small pool of workers that make the display thumbnails.

**Dynamic attach and detach**
- Ctrl+C on a bus, display or OCC unregisters it.
- A bus that crashes, or whose terminal gets closed, misses its heartbeats and is removed by the broker after 6 seconds.
- If the OCC restarts, buses look it up again through the broker automatically.

**Renamed from Assignment 2:** `Callback.ice` → `BusSystem.ice`, `ChatManagerImp` → `OCCIngestionProxy` + `ImageArchive` + `AlertDispatcher`, `CallbackImp` → `BusAlertReceiver`, `Client` → `BusSimulator` + `BusUnit` + `BusCameraProxy`, `Server` → `OCCServer`.

## Building (on a lab computer)

```
gradle build
```

This makes `broker/build/libs/broker.jar`, `occ/...occ.jar`, `bus/...bus.jar` and `display/...display.jar`. The jars use the lab's Ice at `/opt/Ice-3.7.9/lib/ice-3.7.9.jar`. Lab computers share the home folder, so you only need to build once.

```
chmod +x scripts/*.sh
```

Set the broker's computer in `scripts/lab.cfg` (`BROKER_HOST=...`). That's the only address you need to change.

## Video demo (live screenshots)

**Buses have to be started while sitting at each computer** (not over SSH), because they screenshot that computer's real screen.

| Computer | Terminals | Commands |
|---|---|---|
| 1 (BROKER_HOST) | 2 | `./scripts/start_broker.sh` and `./scripts/start_occ.sh` |
| 2 | 1 | `./scripts/start_display.sh station1` |
| 3 | 1 | `./scripts/start_display.sh station2` |
| 4 | 4 | `./scripts/start_bus.sh 1` ... `./scripts/start_bus.sh 4` |
| 5 | 4 | buses 5 to 8 |
| 6 | 4 | buses 9 to 12 |
| 7 | 4 | buses 13 to 16 |
| 8 | 4 | buses 17 to 20 |
| 9 | 4 | buses 21 to 24 |

Start them in this order: broker, then OCC, then the 2 displays, then the buses. They also work in any other order, because everyone waits for the broker and the broker catches up anyone who joins late.

**Swap step (while the system is running):**
1. Press Ctrl+C on bus 1 and bus 2 (computer 4). Their tiles disappear from both displays.
2. Open these apps full screen and start one bus on each computer:

| Bus | Computer | App on screen | Command |
|---|---|---|---|
| 25 | 4 | System Monitor (`gnome-system-monitor`) | `./scripts/start_bus.sh 25` |
| 26 | 5 | LibreOffice Writer, "I'm driving BusId 26", font size 60 | `./scripts/start_bus.sh 26` |
| 27 | 6 | LibreOffice Calc, a cell with "I'm driving BusId 27", font size 60 | `./scripts/start_bus.sh 27` |
| 28 | 7 | LibreOffice Impress, "I'm driving BusId 28", font size 60 | `./scripts/start_bus.sh 28` |

Tiles 25 to 28 appear on both displays and show those apps live.

Useful bus options: `--interval 1000` (ms between images), `--mix 70,10,10,10` (percent NORMAL, RISK, CRITICAL, GENERALINTEREST), `--scale 0.5` (screenshot size).

## Benchmarks (all over SSH, one terminal)

**One time setup:**
1. Passwordless SSH between lab computers (the home folder is shared, so this works for all of them):
   ```
   ssh-keygen -t ed25519      (press Enter for every question)
   cat ~/.ssh/id_ed25519.pub >> ~/.ssh/authorized_keys
   ```
2. Make the screenshot pool (100 screenshots in `./pool`) on a virtual screen:
   ```
   ./scripts/xvfb_camera.sh java ImageGenerator.java pool 100 250
   ```
   Or run `java ImageGenerator.java pool 100 250` while sitting at a lab computer.
3. Put the lab computers you're using into `scripts/lab.cfg` (`OCC_HOST`, `DISPLAY_HOSTS`, `BUS_HOSTS`), along with the test settings (`INTERVAL`, `COUNT`, `MIX`, `THREADPOOL`).

**Each run:**
```
ssh <you>@unix.engr.uvic.ca
ssh elw-b238-XX
cd <project folder>
./scripts/run_experiment.sh 10 run1
./scripts/run_experiment.sh 50 run1
./scripts/run_experiment.sh 100 run1
./scripts/run_experiment.sh 100 burst --interval 0
```
Repeat with `run2` and `run3` to get the mean and spread.

Each run starts everything, splits the buses evenly across `BUS_HOSTS`, starts every bus at the same moment, waits for them to finish, stops everything, and prints the metrics.

**Output:**
- `results/<N>buses_<label>/`: raw CSVs (`bus_<id>.csv`, `bus_<id>_summary.csv`, `occ_archive.csv`), logs, `setup.txt` (cores and memory of every computer), and `summary.csv`
- `results/all_runs.csv`: one line per run, ready for the Excel graphs

**Metrics** (`scripts/analyze.py`):
- **Throughput:** images stored ÷ time from the first image received to the last image stored
- **Latency:** CRITICAL images only, from the bus sending the image to the ACTION alert arriving back at that bus. Both times are taken on the bus, so the computers' clocks don't need to match. The first `WARMUP` images per bus are left out.
- **Jitter:** standard deviation of latency (variance is also given)
- **Success rate:** (images stored ÷ images sent) × 100, and ((GENERALINTEREST notifications received by all buses ÷ number of buses) ÷ GENERALINTEREST images sent) × 100

## Notes for the report

- **File names:** `./storage/<busId>/TAG-YYYY-MM-DD-HH:MM:SS_<seq>.jpg`. The time is when the OCC received the image. `_<seq>` keeps names unique when a bus sends several images in the same second. Colons are fine on Linux (the lab machines) but not allowed on Windows.
- **Storage location:** `./storage` is in the shared home folder, which is a network drive. So the disk writes in the benchmarks include network file system time.
- **Tags** are random with a fixed seed per bus, so every run of a given configuration sends exactly the same tags.
- **Notifications** are sent oneway and asynchronously, so a broadcast to 100 buses doesn't block the OCC thread that's handling the image.
