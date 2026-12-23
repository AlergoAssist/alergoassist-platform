variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "cidr" {
  type = string
}

variable "az_ids" {
  type = list(string)
}

variable "request_peering" {
  type = bool
}

variable "route_peering" {
  type = bool
}

variable "bastion_ip" {
  type     = string
  nullable = true
}

variable "ad" {
  type = object({
    hostname         = string
    ip               = string
    base_dn          = string
    user_search_base = optional(string, "")
  })
  default  = null
  nullable = true
}

variable "shared_account_id" {
  type = string
}

variable "shared_vpc_id" {
  type = string
}

variable "shared_cidr" {
  type = string
}

variable "nat_enabled" {
  type    = bool
  default = false
}
