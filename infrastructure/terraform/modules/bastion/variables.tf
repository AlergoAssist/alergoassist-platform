variable "name" {
  type = string
}

variable "enabled" {
  type    = bool
  default = false
}

variable "vpc_id" {
  type = string
}

variable "vpc_cidr" {
  type = string
}

variable "az_id" {
  type    = string
  default = "use1-az2"
}

variable "subnet_cidr" {
  type    = string
  default = "10.20.1.0/24"
}

variable "ami_id" {
  type     = string
  default  = null
  nullable = true
}

variable "instance_type" {
  type    = string
  default = "t3.micro"
}

variable "key_name" {
  type     = string
  default  = null
  nullable = true
}

variable "admin_cidrs" {
  type    = list(string)
  default = []
}

variable "instance_profile_name" {
  type     = string
  default  = null
  nullable = true
}

variable "internet_gateway_id" {
  type     = string
  default  = null
  nullable = true
}
