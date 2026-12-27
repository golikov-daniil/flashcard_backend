data "aws_caller_identity" "current" {}
data "aws_partition" "current" {}
data "aws_vpc" "default" { default = true }

data "aws_subnets" "default" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default.id]
  }
}

data "aws_ssm_parameter" "ami" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}

locals {
  parameter_name      = "/${var.name}/app-env"
  site_parameter_name = "/${var.name}/site-address"
  table_arns = [for name in values(var.table_names) :
    "arn:${data.aws_partition.current.partition}:dynamodb:${var.region}:${data.aws_caller_identity.current.account_id}:table/${name}"
  ]
}

resource "aws_ecr_repository" "app" {
  name                 = var.name
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration { scan_on_push = true }
}

resource "aws_iam_role" "instance" {
  name = "${var.name}-ec2"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Principal = { Service = "ec2.amazonaws.com" }, Action = "sts:AssumeRole" }]
  })
}

resource "aws_iam_role_policy_attachment" "ssm" {
  role       = aws_iam_role.instance.name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_role_policy" "app" {
  name = "${var.name}-runtime"
  role = aws_iam_role.instance.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:UpdateItem", "dynamodb:Query", "dynamodb:Scan", "dynamodb:ConditionCheckItem"], Resource = local.table_arns },
      { Effect = "Allow", Action = ["s3:GetObject", "s3:PutObject"], Resource = "arn:${data.aws_partition.current.partition}:s3:::${var.s3_bucket_name}/*" },
      { Effect = "Allow", Action = ["ssm:GetParameter"], Resource = ["arn:${data.aws_partition.current.partition}:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:parameter${local.parameter_name}", "arn:${data.aws_partition.current.partition}:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:parameter${local.site_parameter_name}"] },
      { Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*" },
      { Effect = "Allow", Action = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"], Resource = aws_ecr_repository.app.arn }
    ]
  })
}

resource "aws_iam_instance_profile" "instance" {
  name = "${var.name}-ec2"
  role = aws_iam_role.instance.name
}

resource "aws_security_group" "web" {
  name        = "${var.name}-web"
  description = "Public HTTP and HTTPS for Caddy"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description = "HTTP and ACME"
    from_port   = 80
    to_port     = 80
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  ingress {
    description = "HTTPS"
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_instance" "this" {
  ami                         = data.aws_ssm_parameter.ami.value
  instance_type               = var.instance_type
  subnet_id                   = sort(data.aws_subnets.default.ids)[0]
  associate_public_ip_address = true
  iam_instance_profile        = aws_iam_instance_profile.instance.name
  vpc_security_group_ids      = [aws_security_group.web.id]

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 2
  }
  root_block_device {
    encrypted   = true
    volume_type = "gp3"
    volume_size = var.root_volume_gb
  }
  user_data = templatefile("${path.module}/user-data.sh.tftpl", {
    compose_b64 = base64encode(file("${path.module}/../../deploy/ec2/compose.yaml"))
    caddy_b64   = base64encode(file("${path.module}/../../deploy/ec2/Caddyfile"))
    deploy_b64  = base64encode(file("${path.module}/../../deploy/ec2/deploy.py"))
    config_b64 = base64encode(join("\n", [
      "SITE_PARAMETER_NAME=${local.site_parameter_name}",
      "AWS_REGION=${var.region}",
      "ECR_REPOSITORY=${aws_ecr_repository.app.repository_url}",
      "PARAMETER_NAME=${local.parameter_name}",
      "AWS_S3_BUCKET_NAME=${var.s3_bucket_name}",
      "DYNAMODB_USERS_TABLE=${var.table_names.users}",
      "DYNAMODB_USER_IDENTIFIERS_TABLE=${var.table_names.user_identifiers}",
      "DYNAMODB_DECKS_TABLE=${var.table_names.decks}",
      "DYNAMODB_CARDS_TABLE=${var.table_names.cards}",
      ""
    ]))
  })
  # Bootstrap runs only on first boot. Replacements require deliberate review.
  user_data_replace_on_change = true
  tags                        = { Name = var.name }

  # Deploy script and settings updates are installed separately on running hosts.
  # Bootstrap changes take effect the next time the instance is replaced.
  lifecycle {
    ignore_changes = [user_data]
  }
}

resource "aws_eip" "this" {
  domain = "vpc"
  tags   = { Name = var.name }
}

resource "aws_eip_association" "this" {
  allocation_id = aws_eip.this.id
  instance_id   = aws_instance.this.id
}
