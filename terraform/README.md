# Deploying RefactorAI to AWS

This folder is infrastructure-as-code (Terraform) that creates everything needed to run
RefactorAI in AWS. Written for someone who hasn't used Terraform before — read the whole thing
once before running anything.

## What gets created, in plain terms

| AWS service | Why it's here |
|---|---|
| **ECR** (Elastic Container Registry) | Stores the backend's Docker image — like a private Docker Hub. |
| **ECS on Fargate** | Runs the backend container. "Fargate" means AWS manages the server for you — you never SSH into a machine. |
| **Application Load Balancer (ALB)** | The public front door for the backend API. Routes traffic to the running container(s) and checks they're healthy. |
| **CloudWatch Logs** | Where the backend's log output goes, so you can debug it after deploying. |
| **Secrets Manager** | Holds the GitHub token for Copilot mode, so it's never written into a file anywhere. |
| **S3** | Stores the frontend's built static files (HTML/JS/CSS). |
| **CloudFront** | A CDN in front of that S3 bucket — gives the frontend HTTPS and fast loading worldwide. |
| **VPC** (a small private network) | Everything above needs to live inside one. Two public subnets across two availability zones — required for the ALB. |

There's no database (RDS) — RefactorAI itself doesn't store anything; every request is
analyzed fresh.

**A cost-saving choice made on purpose**: the backend containers run in the VPC's *public*
subnets instead of private ones behind a NAT Gateway, because a NAT Gateway alone costs
~$32+/month whether or not anyone uses the tool. A security group still blocks all direct
inbound traffic to the containers except from the load balancer, so this doesn't expose
anything — it just skips paying for a private subnet's internet route. `network.tf` explains
this in a comment, along with what to change if this ever needs to be a "real" production
service.

## What this costs

Rough estimate if left running 24/7, in `us-east-1` (US East, N. Virginia), at the small sizes
these files default to: **around $35–45/month** — mostly the ALB (~$16–20/month flat fee) and
the one always-on Fargate task (~$15–18/month at 0.5 vCPU / 1GB). S3, CloudFront, ECR, and
Secrets Manager are all a few dollars or less at low traffic. Actual cost depends on your
region and traffic — check the
[AWS Pricing Calculator](https://calculator.aws) if you want a firmer number.

**If this is just for occasional demos, don't leave it running.** See "Tearing it down" below —
`terraform destroy` removes the ALB and Fargate task (the two costs that run up a bill even
when idle) and you can recreate them in a few minutes whenever you need them again.

## Prerequisites

1. **An AWS account**, and an IAM user or role with permission to create the resources above
   (an `AdministratorAccess` policy is the easiest way to guarantee this for a personal/sandbox
   account — ask whoever owns the AWS account if you're not sure what you have).
2. **AWS CLI**, configured with credentials:
   ```bash
   aws configure
   ```
   (installer: https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html)
3. **Terraform** (1.5 or newer): https://developer.hashicorp.com/terraform/install
4. **Docker Desktop**, running: https://www.docker.com/products/docker-desktop/ — needed to
   build the backend's container image.

## First-time deploy — step by step

All commands below are run from inside this `terraform/` folder.

### 1. Review and initialize

```bash
terraform init
```

Downloads the AWS provider plugin. Safe to run — this doesn't touch your AWS account.

### 2. See what it's about to create

```bash
terraform plan
```

Review the list. Nothing is created yet.

### 3. Create the infrastructure

```bash
terraform apply
```

Type `yes` when prompted. This takes a few minutes (mostly waiting on the load balancer and
CloudFront distribution). When it finishes, it prints a list of **outputs** — URLs and names
you'll need next. You can see them again any time with `terraform output`.

At this point, the ECS service exists but has no working container yet (the ECR repo is
empty) — that's expected, continue to the next step.

### 4. Push the backend image and deploy it

```bash
./deploy-backend.sh
```

Builds `backend/Dockerfile`, pushes it to ECR, and tells ECS to start running it. Give it a
minute or two, then check `terraform output backend_url` in a browser — appending
`/actuator/health` should show `{"status":"UP"}`.

### 5. Build and deploy the frontend

```bash
./deploy-frontend.sh
```

Builds the React app and uploads it to S3/CloudFront. When it finishes, open the printed
**frontend_url** — that's the live site.

### 6. Point the frontend at the backend

Open the frontend URL from step 5. In the **API** field near the top, replace the default with
your backend URL from step 4, plus `/api` — e.g. `http://<alb-dns-name>/api`
(`terraform output backend_url` gives you the base).

You're running. By default this uses the local rule-based planner (`planner_provider = "local"`
in `variables.tf`) — no GitHub token needed.

## Switching on the real Copilot planner (optional)

1. Put a real GitHub token with Copilot access into the secret Terraform already created:
   ```bash
   aws secretsmanager put-secret-value \
     --secret-id "$(terraform output -raw github_token_secret_name)" \
     --secret-string "<your-token>"
   ```
2. Change `planner_provider` to `"copilot"` — either edit the default in `variables.tf`, or pass
   it on the command line so you don't have to edit a file:
   ```bash
   terraform apply -var="planner_provider=copilot"
   ```
3. Force ECS to pick up the change (a plain `terraform apply` updates the task definition, but
   running tasks need a restart to read the new environment variable):
   ```bash
   aws ecs update-service --cluster "$(terraform output -raw ecs_cluster_name)" \
     --service "$(terraform output -raw ecs_service_name)" --force-new-deployment
   ```

Read the data-retention note in the main [SETUP.md](../SETUP.md) before doing this against real
company code — it applies here too.

## Making a code change and redeploying

- Backend code changed? Run `./deploy-backend.sh` again.
- Frontend code changed? Run `./deploy-frontend.sh` again.
- Changed something in the `.tf` files themselves (e.g. `desired_count`, `task_cpu`)? Run
  `terraform apply` again.

## Tearing it down

```bash
terraform destroy
```

Type `yes` when prompted. Removes everything this created — the ALB, the Fargate service, the
S3 bucket contents, the CloudFront distribution, all of it. This is the main way to stop being
billed. It does **not** touch anything outside this Terraform folder's own state (your AWS
account, other projects, etc. are untouched).

## Files in this folder

| File | Contents |
|---|---|
| `versions.tf` | Terraform/provider version requirements |
| `variables.tf` | Every setting you might want to change (region, task size, planner mode, ...) |
| `network.tf` | VPC, subnets, security groups |
| `ecs.tf` | ECR, ECS cluster/service/task, the ALB |
| `secrets.tf` | The GitHub token placeholder secret |
| `frontend.tf` | S3 bucket + CloudFront distribution |
| `outputs.tf` | The URLs/names printed after `terraform apply` |
| `deploy-backend.sh` / `deploy-frontend.sh` | Build-and-push helper scripts (see step 4/5 above) |

## This wasn't run or tested end-to-end

These files were written and reviewed carefully, but not applied against a real AWS account —
there was no AWS CLI/Terraform/Docker available in the environment that generated them. Before
you trust this with anything important: run `terraform validate` first (catches syntax
mistakes for free, no AWS account needed), then work through the steps above once on a
throwaway/sandbox AWS account if you have one.
