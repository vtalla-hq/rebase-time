# Generated at apply and sent through write-only arguments, so neither the plan nor the state file
# holds them. Raising value_wo_version makes a new value. For the database that also needs an
# ALTER ROLE: the postgres image reads its password only when the volume is empty.

ephemeral "random_password" "secret" {
  for_each = local.secrets
  length   = 48
  special  = false
}

resource "aws_ssm_parameter" "secret" {
  for_each         = local.secrets
  name             = "/rebase/${each.key}"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.secret[each.key].result
  value_wo_version = 1
}
