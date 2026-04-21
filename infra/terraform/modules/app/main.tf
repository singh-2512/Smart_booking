# ECS Fargate: one image, two services (STACK-16, AWS-05/06/12/13/15).
#   api    — private subnets behind the ALB; Flyway migrations at start-up
#   worker — private subnets, no inbound traffic; outbox relay, notifications, expiry
# Each task runs an ADOT collector sidecar: the application sends OTLP traces and metrics to
# localhost, the sidecar forwards traces to X-Ray and metrics to CloudWatch (EMF) (OBS-06).
#
# IAM (SEC-11): the execution role can read exactly the secrets each container needs; the API task
# role has telemetry permissions only; the worker task role adds the notification queue and SES.
# CI deploys new images by registering task-definition revisions, so the services ignore
# task_definition drift (see docs/deployment.md).

data "aws_region" "current" {}

locals {
  region = data.aws_region.current.region
  image  = "${aws_ecr_repository.backend.repository_url}:${var.image_tag}"

  common_env = [
    { name = "SPRING_PROFILES_ACTIVE", value = "prod" },
    { name = "DB_URL", value = "jdbc:postgresql://${var.db_endpoint}/${var.db_name}?sslmode=require" },
    { name = "DB_USERNAME", value = var.db_username },
    { name = "REDIS_HOST", value = var.redis_host },
    { name = "APP_PUBLIC_ORIGIN", value = "https://${var.app_domain}" },
    { name = "AWS_REGION", value = local.region },
    { name = "TRACING_EXPORT_ENABLED", value = "true" },
    { name = "OTEL_TRACES_ENDPOINT", value = "http://localhost:4318/v1/traces" },
    { name = "MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED", value = "true" },
    { name = "MANAGEMENT_OTLP_METRICS_EXPORT_URL", value = "http://localhost:4318/v1/metrics" },
    { name = "JAVA_TOOL_OPTIONS", value = "-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError" },
  ]

  # Readiness via the management port; the JRE image has bash but no curl (same as Compose).
  health_check = {
    command     = ["CMD", "bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8081 && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"UP\"' <&3"]
    interval    = 15
    timeout     = 5
    retries     = 4
    startPeriod = 90
  }

  adot = {
    name      = "adot"
    image     = var.adot_image
    essential = false # telemetry loss must not stop bookings
    command   = ["--config=/etc/ecs/ecs-default-config.yaml"]
    cpu       = 64
    memory    = 192
  }
}

# ---------------------------------------------------------------- ECR (AWS-06)
resource "aws_ecr_repository" "backend" {
  name                 = "${var.name}-backend"
  image_tag_mutability = "IMMUTABLE" # a tag always means the same image (CI tags with the git SHA)
  image_scanning_configuration {
    scan_on_push = true
  }
  encryption_configuration {
    encryption_type = "AES256"
  }
}

resource "aws_ecr_lifecycle_policy" "backend" {
  repository = aws_ecr_repository.backend.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the 30 most recent images"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 30 }
      action       = { type = "expire" }
    }]
  })
}

# ---------------------------------------------------------------- secrets the application needs
# Created empty: the operator stores the PEM key once (docs/deployment.md). Terraform never holds it.
# Optional first administrator (AUTH-14): created at API start-up when admin_bootstrap_email is set
# and the operator has stored a password here. Remove the email again after the first start.
resource "aws_secretsmanager_secret" "admin_bootstrap" {
  count                   = var.admin_bootstrap_email == "" ? 0 : 1
  name                    = "${var.name}/admin-bootstrap-password"
  description             = "Initial administrator password (API: ADMIN_BOOTSTRAP_PASSWORD)."
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret" "jwt" {
  name                    = "${var.name}/jwt-signing-key"
  description             = "PKCS#8 PEM RSA private key for access tokens (API: JWT_SIGNING_KEY)."
  recovery_window_in_days = 7
}

# ---------------------------------------------------------------- logs
resource "aws_cloudwatch_log_group" "this" {
  for_each          = toset(["api", "worker"])
  name              = "/ecs/${var.name}/${each.value}"
  retention_in_days = var.log_retention_days
}

# ---------------------------------------------------------------- IAM
data "aws_iam_policy_document" "ecs_tasks_assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "execution" {
  name               = "${var.name}-ecs-execution"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

resource "aws_iam_role_policy_attachment" "execution_managed" {
  role       = aws_iam_role.execution.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

data "aws_iam_policy_document" "execution_secrets" {
  statement {
    sid     = "ReadApplicationSecrets"
    actions = ["secretsmanager:GetSecretValue"]
    resources = concat([
      var.db_master_secret_arn,
      var.redis_auth_secret_arn,
      aws_secretsmanager_secret.jwt.arn,
      var.origin_secret_arn,
    ], aws_secretsmanager_secret.admin_bootstrap[*].arn)
  }
}

resource "aws_iam_role_policy" "execution_secrets" {
  name   = "read-application-secrets"
  role   = aws_iam_role.execution.id
  policy = data.aws_iam_policy_document.execution_secrets.json
}

data "aws_iam_policy_document" "telemetry" {
  statement {
    sid = "Traces"
    actions = [
      "xray:PutTraceSegments", "xray:PutTelemetryRecords", "xray:GetSamplingRules",
      "xray:GetSamplingTargets",
    ]
    resources = ["*"] # X-Ray has no resource-level permissions for these actions
  }
  statement {
    sid       = "EmbeddedMetricFormat"
    actions   = ["logs:CreateLogGroup", "logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams"]
    resources = ["arn:aws:logs:${local.region}:${var.account_id}:log-group:/aws/ecs/application/metrics*"]
  }
}

resource "aws_iam_role" "api_task" {
  name               = "${var.name}-api-task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

resource "aws_iam_role_policy" "api_telemetry" {
  name   = "telemetry"
  role   = aws_iam_role.api_task.id
  policy = data.aws_iam_policy_document.telemetry.json
}

# Only the API stores photographs, and only under media/resources/ (SEC-11).
data "aws_iam_policy_document" "api_media" {
  statement {
    sid       = "ResourcePhotos"
    actions   = ["s3:PutObject", "s3:DeleteObject"]
    resources = ["${var.media_bucket_arn}/media/resources/*"]
  }
}

resource "aws_iam_role_policy" "api_media" {
  name   = "media"
  role   = aws_iam_role.api_task.id
  policy = data.aws_iam_policy_document.api_media.json
}

resource "aws_iam_role" "worker_task" {
  name               = "${var.name}-worker-task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

resource "aws_iam_role_policy" "worker_telemetry" {
  name   = "telemetry"
  role   = aws_iam_role.worker_task.id
  policy = data.aws_iam_policy_document.telemetry.json
}

data "aws_iam_policy_document" "worker" {
  statement {
    sid = "NotificationQueue"
    actions = [
      "sqs:SendMessage", "sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:ChangeMessageVisibility",
      "sqs:GetQueueUrl", "sqs:GetQueueAttributes",
    ]
    resources = [var.queue_arn]
  }
  statement {
    sid       = "DeadLetterDepth"
    actions   = ["sqs:GetQueueUrl", "sqs:GetQueueAttributes"]
    resources = [var.dlq_arn]
  }
  statement {
    sid       = "SendEmail"
    actions   = ["ses:SendEmail"]
    resources = [var.ses_identity_arn, "arn:aws:ses:${local.region}:${var.account_id}:configuration-set/${var.ses_configuration_set}"]
  }
}

resource "aws_iam_role_policy" "worker" {
  name   = "notifications"
  role   = aws_iam_role.worker_task.id
  policy = data.aws_iam_policy_document.worker.json
}

# ---------------------------------------------------------------- cluster and tasks
resource "aws_ecs_cluster" "this" {
  name = var.name
  setting {
    name  = "containerInsights"
    value = "enabled"
  }
}

resource "aws_ecs_task_definition" "api" {
  family                   = "${var.name}-api"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.api_cpu
  memory                   = var.api_memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.api_task.arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([
    {
      name         = "api"
      image        = local.image
      essential    = true
      portMappings = [{ containerPort = 8080, protocol = "tcp" }, { containerPort = 8081, protocol = "tcp" }]
      environment = concat(local.common_env, [
        { name = "APP_RUNTIME_ROLE", value = "API" },
        { name = "SPRING_APPLICATION_NAME", value = "smart-booking-api" },
        { name = "APP_TRUSTED_PROXIES", value = join(",", var.alb_subnet_cidrs) },
        { name = "MEDIA_BUCKET", value = var.media_bucket },
      ], var.admin_bootstrap_email == "" ? [] : [{ name = "ADMIN_BOOTSTRAP_EMAIL", value = var.admin_bootstrap_email }])
      secrets = concat([
        { name = "DB_PASSWORD", valueFrom = "${var.db_master_secret_arn}:password::" },
        { name = "REDIS_PASSWORD", valueFrom = var.redis_auth_secret_arn },
        { name = "JWT_SIGNING_KEY", valueFrom = aws_secretsmanager_secret.jwt.arn },
        { name = "APP_ORIGIN_VERIFY_SECRET", valueFrom = var.origin_secret_arn },
      ], [for s in aws_secretsmanager_secret.admin_bootstrap : { name = "ADMIN_BOOTSTRAP_PASSWORD", valueFrom = s.arn }])
      healthCheck      = local.health_check
      logConfiguration = { logDriver = "awslogs", options = { awslogs-group = aws_cloudwatch_log_group.this["api"].name, awslogs-region = local.region, awslogs-stream-prefix = "api" } }
    },
    merge(local.adot, {
      logConfiguration = { logDriver = "awslogs", options = { awslogs-group = aws_cloudwatch_log_group.this["api"].name, awslogs-region = local.region, awslogs-stream-prefix = "adot" } }
    }),
  ])
}

resource "aws_ecs_task_definition" "worker" {
  family                   = "${var.name}-worker"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.worker_cpu
  memory                   = var.worker_memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.worker_task.arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([
    {
      name      = "worker"
      image     = local.image
      essential = true
      environment = concat(local.common_env, [
        { name = "APP_RUNTIME_ROLE", value = "WORKER" },
        { name = "SPRING_APPLICATION_NAME", value = "smart-booking-worker" },
        { name = "FLYWAY_ENABLED", value = "false" }, # the API owns migrations
        { name = "SERVER_PORT", value = "8081" },     # one port: probes and metrics only
        { name = "NOTIFICATION_QUEUE", value = var.queue_name },
        { name = "NOTIFICATION_DLQ", value = var.dlq_name },
        { name = "EMAIL_FROM", value = var.email_from },
      ])
      # No Redis password and no JWT key: the worker uses neither (STACK-T002).
      secrets = [
        { name = "DB_PASSWORD", valueFrom = "${var.db_master_secret_arn}:password::" },
      ]
      healthCheck      = local.health_check
      logConfiguration = { logDriver = "awslogs", options = { awslogs-group = aws_cloudwatch_log_group.this["worker"].name, awslogs-region = local.region, awslogs-stream-prefix = "worker" } }
    },
    merge(local.adot, {
      logConfiguration = { logDriver = "awslogs", options = { awslogs-group = aws_cloudwatch_log_group.this["worker"].name, awslogs-region = local.region, awslogs-stream-prefix = "adot" } }
    }),
  ])
}

# ---------------------------------------------------------------- services (AWS-15)
resource "aws_ecs_service" "api" {
  name                              = "api"
  cluster                           = aws_ecs_cluster.this.id
  task_definition                   = aws_ecs_task_definition.api.arn
  desired_count                     = var.api_min_count
  launch_type                       = "FARGATE"
  health_check_grace_period_seconds = 120
  enable_execute_command            = var.enable_execute_command
  propagate_tags                    = "SERVICE"

  network_configuration {
    subnets          = var.app_subnet_ids
    security_groups  = [var.api_security_group_id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = var.target_group_arn
    container_name   = "api"
    container_port   = 8080
  }

  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    ignore_changes = [task_definition, desired_count] # CI deploys images; autoscaling owns the count
  }
}

resource "aws_ecs_service" "worker" {
  name                   = "worker"
  cluster                = aws_ecs_cluster.this.id
  task_definition        = aws_ecs_task_definition.worker.arn
  desired_count          = var.worker_count
  launch_type            = "FARGATE"
  enable_execute_command = var.enable_execute_command
  propagate_tags         = "SERVICE"

  network_configuration {
    subnets          = var.app_subnet_ids
    security_groups  = [var.worker_security_group_id]
    assign_public_ip = false
  }

  # Several workers are safe (SKIP LOCKED leases, lock-ordered expiry); during a deploy the old
  # and new tasks briefly run side by side.
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    ignore_changes = [task_definition]
  }
}

resource "aws_appautoscaling_target" "api" {
  service_namespace  = "ecs"
  resource_id        = "service/${aws_ecs_cluster.this.name}/${aws_ecs_service.api.name}"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = var.api_min_count
  max_capacity       = var.api_max_count
}

resource "aws_appautoscaling_policy" "api_cpu" {
  name               = "${var.name}-api-cpu"
  service_namespace  = aws_appautoscaling_target.api.service_namespace
  resource_id        = aws_appautoscaling_target.api.resource_id
  scalable_dimension = aws_appautoscaling_target.api.scalable_dimension
  policy_type        = "TargetTrackingScaling"
  target_tracking_scaling_policy_configuration {
    target_value       = 60
    scale_in_cooldown  = 300
    scale_out_cooldown = 60
    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }
  }
}
