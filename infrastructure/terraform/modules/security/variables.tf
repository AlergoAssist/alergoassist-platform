variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "vpc_cidr" {
  type = string
}

variable "services" {
  type = set(string)
}

variable "ports" {
  type = map(number)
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

variable "internet_egress" {
  type    = bool
  default = false
}

variable "notification_mail_enabled" {
  type    = bool
  default = false
}
