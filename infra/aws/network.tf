# A public subnet, because a private one needs a NAT gateway, which costs more than the server.
# Nothing can connect in: the security group has no inbound rule.

resource "aws_vpc" "main" {
  cidr_block = "10.20.0.0/24"
  tags       = { Name = "rebase" }
}

resource "aws_subnet" "public" {
  vpc_id                  = aws_vpc.main.id
  cidr_block              = "10.20.0.0/26"
  map_public_ip_on_launch = false
  tags                    = { Name = "rebase-public" }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.main.id
  }
}

resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

resource "aws_security_group" "host" {
  name        = "rebase-host"
  description = "No inbound. Operators come in through SSM."
  vpc_id      = aws_vpc.main.id

  ingress = [] # stated, so a rule added by hand is removed on the next apply

  egress {
    description = "HTTPS to AWS, GitHub, Docker Hub and Maven Central"
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
}
