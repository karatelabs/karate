# Running the profiling bench on EC2

> The runbook for measurements a laptop is too noisy to make. Method and results:
> [PROFILING.md](./PROFILING.md). JS engine work: [JS_PERF.md](./JS_PERF.md).
>
> **Everything here costs money and nothing stops on its own.** Two hosts are ~$1.16/hour, about
> $28 a day if forgotten. Read [Teardown](#7-teardown) first.

---

## 1. What it builds

```
       your laptop                     one AZ, one cluster placement group
  ┌──────────────────┐            ┌──────────────────────┬──────────────────────┐
  │ etc/ec2/*.sh     │──── ssh ──►│ injector             │ mock                 │
  │ private .env     │            │ c7g.4xlarge, 16 vCPU │ c7g.4xlarge, 16 vCPU │
  │ results/         │◄─ rsync ───│ gatling + karate     │ LatencyMock only     │
  └──────────────────┘            └──────────┬───────────┴──────────────────────┘
                                             └── private IP, same AZ ──►
```

| Work | Topology |
|---|---|
| Gatling parity, HTTP soaks | two hosts |
| `js-*` matrices, soaks with no HTTP | `provision.sh --single` |

Graviton (`c7g`) is deliberate: one vCPU is one physical core, with no SMT or turbo jitter. **Never
use a T-series**; burst credits throttle silently.

---

## 2. Prerequisites

- The `aws` CLI with a profile that can run EC2, and `rsync`.
- A vCPU quota of at least 32 for on-demand standard instances (`L-1216C47A`).
- An EC2 key pair, with the private key on your machine.

`bootstrap.sh` clones the public repo on each host and builds there, so **the bench measures the
branch, not your working tree**, unless you use [`--sync`](#43-testing-unpushed-work).

---

## 3. The env file

Every script reads one file. Keep it **outside this repo**, which is public.

```bash
export KARATE_PROFILING_ENV=~/somewhere/private/karate-ec2.env
```

```bash
# --- AWS ---
export AWS_PROFILE=your-profile
export AWS_REGION=us-east-2
export KP_AZ=us-east-2b              # ONE az: a cluster placement group cannot span them
export KP_SUBNET=subnet-xxxxxxxx     # a public subnet in that az
export KP_VPC=vpc-xxxxxxxx

# --- the bench ---
export KP_INSTANCE_TYPE=c7g.4xlarge
export KP_AMI=ami-xxxxxxxx           # AL2023 arm64; resolve fresh, see below
export KP_KEY_NAME=your-key
export KP_KEY_FILE=/path/to/your-key.pem
export KP_PREFIX=karate-profiling    # names every resource; teardown finds things by it

# --- optional: elastic IPs, so addresses survive a rebuild ---
export KP_EIP_INJECTOR=eipalloc-xxxxxxxx
export KP_EIP_MOCK=eipalloc-xxxxxxxx

# --- local ---
export KP_RESULTS=/path/to/results
export KP_REPO=https://github.com/karatelabs/karate.git
export KP_BRANCH=main
export KP_JDK_URL=https://corretto.aws/downloads/latest/amazon-corretto-24-aarch64-linux-jdk.tar.gz
```

Resolve the current AMI:

```bash
aws ssm get-parameters --names \
  /aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64 \
  --query 'Parameters[0].Value' --output text
```

Existing baselines are on JDK 24. Digests from different JDKs cannot be compared.

---

## 4. The cycle

```bash
cd karate-profiling
etc/ec2/provision.sh                      # ~1 min
etc/ec2/bootstrap.sh                      # ~3.5 min
etc/ec2/calibrate.sh --tier 50ms --tls    # the mock's limits on THIS machine, archived to $KP_RESULTS
etc/ec2/matrix.sh --tier 50ms --pairs 10 --iterations 1600 --users 8 --tls --pooled --label my-cell
etc/ec2/collect.sh                        # pulls digests, prints the table
# then tear down, every time: §7
```

### 4.0 Verify the scripts first

**A script not run since its last edit is unproven.** Before a session that will produce numbers, run
the parts of this that cover your lane (~15 minutes and $0.30 for all of it):

```bash
etc/ec2/selftest.sh                       # free, needs no hosts
etc/ec2/provision.sh && etc/ec2/bootstrap.sh
etc/ec2/bootstrap.sh --sync               # with a dirty tree, the next digest must say +DIRTY
etc/ec2/calibrate.sh --tier 10ms --ramp 1,4 --per-user 40 --settle 5s
etc/ec2/matrix.sh --tier 10ms --pairs 2 --iterations 400 --users 4 --label verify
jar=$(etc/js-arm.sh HEAD)                 # the js lane
etc/ec2/js-matrix.sh --quick --jar-a "$jar" --jar-b "$jar" --label verify-js   # must say "null control"
etc/ec2/collect.sh                        # must say every run has its digest here

# prove collect fails when a digest is missing: this must exit 1 and name the directory
d='~/karate/karate-profiling/target/profiling/suite-soak-2026-01-01-000000'
etc/ec2/ssh.sh injector "mkdir -p $d"
etc/ec2/collect.sh; echo "exit=$?"
etc/ec2/ssh.sh injector "rm -rf $d"
```

### 4.1 provision

Creates the security group (ssh from your current address only), placement group and instances.
Safe to re-run, and re-running fixes ssh access after your address changes.

### 4.2 bootstrap

Applies kernel settings, installs the JDK, clones and builds. `--rebuild` only refreshes the source.
The build needs Maven 3.9 or later and AL2023's `dnf` ships 3.8.4, so the build step fails until
Maven 3.9 is installed on the host by hand.

| Setting | Why |
|---|---|
| `ip_local_port_range = 1024 65535` | An unpooled arm opens a connection per iteration. The default range sustains ~470/s, and the stall reads as "Karate is slower" |
| `tcp_tw_reuse = 1` | The default, 2, only helps loopback |
| `somaxconn = 8192` | The kernel silently clamps the mock's backlog to it |
| `nofile = 65536` | Connection churn exceeds the default of 1024 |

Check the values it prints: a setting that did not apply looks just like one that did.

### 4.3 Testing unpushed work

`etc/ec2/bootstrap.sh --sync` copies your working tree instead of the branch. It needs a full
bootstrap first. **Publish numbers only from a named commit**: push it, then `--rebuild`. Every
digest carries the build commit, marked `+DIRTY` if the tree had changes.

### 4.4 The Gatling parity matrix

- **Use `matrix.sh`, not hand-run pairs.** It restarts the mock at the right latency, discards a
  warmup run and alternates the leading arm.
- **Give every matrix its own `--label`.** `compare` pairs these runs by timestamp, so two
  unlabelled matrices merge into one plausible table.
- **`--pooled` affects only the Karate arm**; Gatling already keeps connections alive. Check
  `distinctPeerPorts`: about equal to users when pooled, to iterations when not.
- **To compare two configurations, run both in one session** rather than reusing an old table.
  Sessions drift by as much as the effects being measured. The plain arm is then a free control: its
  throughput should match across the two.
- **`--local-mock`** runs the mock on the injector, to isolate the effect of sharing a host. It also
  starts a cold mock per run, so its high mock CPU is warmup rather than contention.

### 4.5 Soaks

Start with `nohup`, so the run survives your ssh session. The digest appears only when it finishes.

```bash
# Runner suite soak: two hosts, TLS, ~2 h. Writes ~12 GB of reports it never sends home.
etc/ec2/provision.sh --volume-gb 150
etc/ec2/bootstrap.sh
etc/ec2/mock.sh start 50ms 8443 tls
mock=$(etc/ec2/ssh.sh mock-private)
etc/ec2/ssh.sh injector "cd ~/karate/karate-profiling && nohup env PROFILING_SKIP_BUILD=1 \
    etc/run.sh suite-soak --iterations 350000 --threads 8 --soak --xmx 8g \
    --mock-url https://$mock:8443 -Dkarate.profiling.reports=all \
    -Dprofiling.soak.suites=4 --timeout 3h > ~/soak.log 2>&1 &"
```

```bash
# Gatling soak: two hosts, 1 h
etc/ec2/mock.sh start 10ms 8090
mock=$(etc/ec2/ssh.sh mock-private)
etc/ec2/ssh.sh injector "cd ~/karate/karate-profiling && nohup env PROFILING_SKIP_BUILD=1 \
    etc/run.sh gatling-http-karate --duration 1h --soak --threads 8 \
    --mock-url http://$mock:8090 -Dkarate.profiling.pooled=true --timeout 90m \
    > ~/soak.log 2>&1 &"
```

```bash
# No HTTP: one host (provision.sh --single)
etc/ec2/ssh.sh injector 'cd ~/karate/karate-profiling && \
  nohup env PROFILING_SKIP_BUILD=1 etc/run.sh scope-capture-bound \
  --duration 1h --threads 8 --soak --gc-roots > ~/soak.log 2>&1 &'
```

- **Always pass `--soak`**, or the digest covers only the last ~25 minutes.
- **An iteration-bounded run needs `--timeout`.** Size it from a rehearsal, generously.
- **Check `elapsedMs` against the window you asked for.**
- **Watch it** with `etc/ec2/ssh.sh injector 'tail -3 ~/soak.log'`, or
  `ps -eo etime,cmd | grep "[C]hild"`. A plain `pgrep -f` over ssh matches its own command line.
- **Collect after the parent finishes**, about a minute after the child exits.

### 4.6 The karate-js A/B matrix (one host, no mock)

```bash
etc/ec2/provision.sh --single               # ~$0.58/hour
etc/ec2/bootstrap.sh
jar_a=$(etc/js-arm.sh <base-ref>)           # built locally, so unpushed commits work
jar_b=$(etc/js-arm.sh <candidate-ref>)
etc/ec2/js-matrix.sh --jar-a "$jar_a" --jar-b "$jar_b" --pairs 4 --label my-ab   # ~55 min
etc/ec2/collect.sh
# then tear down: §7
```

- **Debug the harness on your laptop**, where the same workloads run in ~15 s with `--iterations 2000
  --warmup 2s`. On the bench, `--quick` checks the plumbing in ~90 s and is not a measurement.
- `--engine-b rhino-best` in place of `--jar-b` compares with Rhino.
- `--sysprop-b some.flag=false` sets a property on one arm. Use it to run the candidate with its
  feature off, which should match the base.
- `--label` is required and cannot be reused.
- A failed run loses only its own pair. The rest of the matrix is still usable.

Which matrices to run, and how to qualify the host:
[JS_PERF.md](./JS_PERF.md#measuring-a-change).

### 4.7 collect

Pulls digests, metadata, mock logs and calibrations, then prints the tables. Recordings stay behind;
copy a `run.jfr` by hand if you need one.

**If it exits non-zero, do not tear down.** A digest is missing: the copy dropped it, or the parent
has not finished, or it died. Collecting during a matrix is fine and only prints a note.

### 4.8 Aborting a run

**Kill the child, not the parent.** The parent then writes a digest for what did run.

```bash
etc/ec2/ssh.sh injector 'pkill -f "[p]rofiling.Child"'        # brackets stop it matching itself
etc/ec2/ssh.sh injector 'ps -eo etime,cmd | grep "[C]hild"'   # empty: now wait for the parent
```

Then collect and tear down as usual. Tearing down without collecting discards the evidence
of what went wrong.

---

## 5. Reading the result

Apply the checks in [PROFILING.md §10](./PROFILING.md#checks-a-cell-must-pass). On this bench the
injector should use a small fraction of its 16 cores (0.9–1.7 in past 10 ms cells), and the mock host
should be nearly idle.

Judge a matrix by its own spread, which should be well under the effect, not by agreement with
another machine. **The cost per iteration depends on the machine**: the same 10 ms cell read +0.59 ms
on a laptop and +1.79 ms here. Always name the machine with the number.

---

## 6. Not built

- Auto-stop, or a budget alarm.
- Spot instances. A reclaim mid-matrix would break its pairs.
- A second instance type. Whether the results are specific to Graviton is unknown; an x64 host needs
  a different instance type, AMI and JDK in the env file.
- Recording the mock on its own host. `--record mock` needs a single-host run.

---

## 7. Teardown

1. Wait for the run to finish. `collect.sh` also succeeds while one is in flight.
2. Run `etc/ec2/collect.sh`. It must say every run has its digest here.
3. Check the digests are in `$KP_RESULTS`.
4. Run `etc/ec2/teardown.sh --force`.

**Without `--force` it refuses while the injector holds any runs, even collected ones, and the hosts
keep billing.**

It terminates the instances, deletes the placement and security groups, and prints what is still
running. Elastic IPs are disassociated, never released. To check independently, including stopped
instances, which still bill for storage:

```bash
aws ec2 describe-instances --profile "$AWS_PROFILE" --region "$AWS_REGION" \
  --filters Name=instance-state-name,Values=running,pending,stopping,stopped,shutting-down \
  --query 'Reservations[].Instances[].{Id:InstanceId,State:State.Name,Type:InstanceType,Launched:LaunchTime}' \
  --output table
```
