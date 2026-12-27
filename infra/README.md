# Infrastructure

**Nothing here has been deployed.** The Terraform has never been planned or applied against AWS, and the
deploy workflow has never run. What has been checked is listed under each part.

## Metrics and traces on your machine

From the repository root, with `.env` filled in:

```
docker compose -f docker-compose.yml -f infra/observability/compose.yaml up -d
```

| Address | What |
|---|---|
| http://localhost:3000 | Grafana: "Rebase: payments" and "Rebase: services", read-only, no login |
| http://localhost:16686 | Jaeger: a payment run followed through Kafka to the ledger |
| http://localhost:9090 | Prometheus |

The three containers may use 128, 192 and 256 MB (Prometheus, Jaeger, Grafana). Jaeger 2 is built on the
OpenTelemetry Collector, so it receives, filters and shows traces in one container. It keeps a trace if it
reached Kafka, served an API call or failed, and drops the empty polls.

A migrator service named `migrator` is scraped as soon as Compose runs one. No dashboard shows migration
progress yet.

After a few payments have run, this fails if a dashboard query names a metric that does not exist or
returns nothing. On 2026-12-26 it passed 20 queries against the running scheduler:

```
python3 infra/observability/check_dashboards.py
```

## The AWS design

One `t4g.medium` in its own network runs the same Docker Compose file. No EKS, MSK or NAT gateway.

- **No way in from the internet.** The security group has no inbound rule and there is no SSH key.
  Operators use SSM; the `open_scheduler` output prints the command that forwards port 8080. The host has
  a public address only as its way out, on port 443.
- **Secrets** are generated into SSM Parameter Store with write-only arguments, which Terraform leaves out
  of its plan and state. The host reads its two parameters at deploy time. Anyone with root on the host
  can read them from the containers.
- **IAM.** The host may read those two parameters, write its own logs and metrics, and talk to SSM. The
  GitHub role may run one SSM document on one instance; the document accepts only a commit hash on `main`.
- **CloudWatch** gets container logs (kept 14 days) and mails alarms for host, CPU, memory and disk.
- **The budget** mails at 50% of actual and 100% of forecast spending. It does not stop anything.
- The disk is encrypted. There are no backups: replacing the instance loses the (synthetic) data.
- The `dev` profile is off, so nothing hands out tokens. Sign one with the `jwt-secret` parameter.

Check it without an account. The AWS provider is mocked:

```
cd infra/aws
terraform fmt -check -recursive
terraform init -backend=false
terraform validate
terraform test
```

Mocks prove what the configuration says, not that AWS accepts it. Not tested: the boot script, the deploy
script, the CloudWatch agent, the memory left for a build on a 4 GB host, and every IAM permission.

### Deploy workflow

`.github/workflows/deploy.yml` starts only by hand, from `main`, with a full commit hash and the words
`deploy to aws`. It then stops unless the `production` environment on GitHub has the secret
`AWS_DEPLOY_ROLE_ARN` and the variable `AWS_INSTANCE_ID`. Neither exists. Anyone who sets them should also
add a required reviewer to that environment.

## What it would cost

About **US$33 a month** before tax, in `ca-central-1`, running all the time (730 hours). On-demand list
prices, read on 2026-12-26 from the public AWS price files; no free-tier credit for the server is assumed.

| Item | Price | Month |
|---|---|---|
| `t4g.medium`, Linux [1] | $0.0368 per hour | $26.86 |
| Public IPv4 address [2] | $0.005 per hour | $3.65 |
| 30 GB gp3 disk [1] | $0.088 per GB-month | $2.64 |
| 4 alarms, 2 custom metrics [3] | first 10 of each free | $0 |
| Logs, up to 5 GB [3] | then $0.55 per GB | $0 |
| Alarm mail, up to 1,000 [4] | then $2 per 100,000 | $0 |
| Parameter Store, Session Manager, Run Command [5] | no charge on EC2 | $0 |
| Budget notifications [6] | no charge | $0 |
| **Total** | | **$33.15** |

Log volume is an assumption, not a measurement. Data sent out is $0.09 per GB beyond the free allowance.
CPU credits are set to `standard`, so a busy host slows down instead of costing more. Stopping the instance
leaves the disk, $2.64.

Sources, with the publication date in each file:
[1] [AmazonEC2](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/ca-central-1/index.csv), 2026-12-24.
[2] [AmazonVPC](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonVPC/current/ca-central-1/index.csv), 2026-12-14.
[3] [AmazonCloudWatch](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonCloudWatch/current/ca-central-1/index.csv), 2026-12-17.
[4] [AmazonSNS](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonSNS/current/ca-central-1/index.csv), 2026-12-15.
[5] [Systems Manager pricing](https://aws.amazon.com/systems-manager/pricing/).
[6] [AWS Budgets pricing](https://aws.amazon.com/aws-cost-management/aws-budgets/pricing/).
