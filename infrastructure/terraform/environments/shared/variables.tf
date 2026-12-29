variable "peerings" {
  description = "Reviewed environment request IDs and the existing Shared route tables serving Bastion or AD."
  type = map(object({
    id           = string
    route_tables = map(string)
    allow_ldaps  = optional(bool, false)
  }))
  default = {}

  validation {
    condition = alltrue([
      for env, peer in var.peerings : contains(["qa", "prod"], env) &&
      can(regex("^pcx-[a-f0-9]+$", peer.id)) && length(peer.route_tables) > 0 &&
      length(distinct(values(peer.route_tables))) == length(peer.route_tables) &&
      alltrue([for id in values(peer.route_tables) : can(regex("^rtb-[a-f0-9]+$", id))])
    ])
    error_message = "Supply QA or PROD peering IDs and one or more unique Shared route-table IDs per environment."
  }
}

variable "ad_security_group_id" {
  description = "Existing Shared AD security group. The root can add LDAPS rules for opted-in peers."
  type        = string
  default     = null
}

variable "qa_discovery_zone_id" {
  description = "Existing QA private hosted zone managed here only for the Shared VPC association."
  type        = string
  default     = null

  validation {
    condition     = var.qa_discovery_zone_id == null || can(regex("^Z[A-Z0-9]+$", var.qa_discovery_zone_id))
    error_message = "qa_discovery_zone_id must be a valid Route 53 hosted zone ID."
  }
}

variable "ecr_pull_roles" {
  description = "Existing Shared ECR repository names mapped to authorized QA/PROD execution or instance-role ARNs."
  type        = map(set(string))
  default     = {}

  validation {
    condition = alltrue([
      for repo, roles in var.ecr_pull_roles : can(regex("^[a-z0-9]+([._/-][a-z0-9]+)*$", repo)) &&
      length(roles) > 0 && alltrue([
        for role in roles : can(regex("^arn:aws:iam::(072800617177|767398101419):role/[A-Za-z0-9_+=,.@/-]+$", role))
      ])
    ])
    error_message = "Use existing repository names and explicit QA or PROD IAM role ARNs."
  }
}
