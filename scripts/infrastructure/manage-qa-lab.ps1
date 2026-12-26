[CmdletBinding()]
param(
    [ValidateSet('Status', 'Start', 'Stop')]
    [string]$Operation = 'Status',
    [string]$QaProfile = 'alergoassist-qa',
    [string]$SharedProfile = 'alergoassist-shared',
    [string]$Region = 'us-east-1',
    [string]$QaAccountId = '072800617177',
    [string]$SharedAccountId = '763348635102',
    [string]$ClusterName = 'alergoassist-qa',
    [string]$AutoScalingGroupName = 'alergoassist-qa-ecs',
    [string]$RdsIdentifier = 'alergoassist-qa-shared',
    [string]$BastionInstanceId = 'i-016792b0b3dfbf04a',
    [string]$ActiveDirectoryInstanceId = 'i-0ffdc3085b1f12642',
    [string]$BastionSecurityGroupId = 'sg-092b1967248d0dc06',
    [string]$SshSecurityGroupRuleId = 'sgr-05e6de27994dba8a3',
    [string]$TerraformRoot = 'infrastructure/terraform/environments/qa',
    [string]$TerraformVarsPath,
    [string]$TerraformStateBucket,
    [string]$TerraformStateKey,
    [string]$OperationLockKey = 'alergoassist/qa-v2/operations.lock',
    [switch]$Apply,
    [switch]$StartSharedDependencies,
    [switch]$StopRds
)

$ErrorActionPreference = 'Stop'

function Invoke-AwsJson {
    param([string]$ProfileName, [string[]]$Arguments)

    $output = & aws --profile $ProfileName --region $Region @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        $detail = ($output | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Last 1)
        if ([string]::IsNullOrWhiteSpace($detail)) { $detail = 'AWS CLI returned no diagnostic text.' }
        throw "AWS operation '$($Arguments[0..1] -join ' ')' failed for profile '$ProfileName' (exit $LASTEXITCODE): $detail"
    }

    if (-not $output) { return $null }
    return ($output -join "`n") | ConvertFrom-Json
}

function Invoke-AwsText {
    param([string]$ProfileName, [string[]]$Arguments)

    $output = & aws --profile $ProfileName --region $Region @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        $detail = ($output | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Last 1)
        if ([string]::IsNullOrWhiteSpace($detail)) { $detail = 'AWS CLI returned no diagnostic text.' }
        throw "AWS operation '$($Arguments[0..1] -join ' ')' failed for profile '$ProfileName' (exit $LASTEXITCODE): $detail"
    }

    return ($output -join "`n").Trim()
}

function Assert-AwsAccount {
    param([string]$ProfileName, [string]$ExpectedAccountId)

    $account = Invoke-AwsText $ProfileName @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text')
    if ($account -ne $ExpectedAccountId) {
        throw "Profile '$ProfileName' is not authorized for the expected account."
    }
}

function Get-InstanceState {
    param([string]$ProfileName, [string]$InstanceId)

    Invoke-AwsJson $ProfileName @(
        'ec2', 'describe-instances', '--instance-ids', $InstanceId,
        '--query', 'Reservations[0].Instances[0].{id:InstanceId,state:State.Name,publicIp:PublicIpAddress}',
        '--output', 'json'
    )
}

function Get-QaServices {
    $serviceNames = Invoke-AwsJson $QaProfile @(
        'ecs', 'list-services', '--cluster', $ClusterName,
        '--query', 'serviceArns[]', '--output', 'json'
    )

    $names = @($serviceNames | ForEach-Object { ($_ -split '/')[-1] } | Where-Object { $_ })
    if ($names.Count -eq 0) { return @() }

    $arguments = @('ecs', 'describe-services', '--cluster', $ClusterName, '--services') + $names + @(
        '--query', 'services[].{name:serviceName,status:status,desired:desiredCount,running:runningCount,pending:pendingCount,taskDefinition:taskDefinition}',
        '--output', 'json'
    )
    return @(Invoke-AwsJson $QaProfile $arguments)
}

function Get-ExpectedServices {
    $catalogPath = Join-Path $PSScriptRoot '..\..\.github\qa-services.json'
    if (-not (Test-Path -LiteralPath $catalogPath)) {
        throw 'The QA service catalog is required to determine the expected workload set.'
    }
    $catalog = Get-Content -LiteralPath $catalogPath -Raw | ConvertFrom-Json
    $catalogConsultation = @($catalog.services | Where-Object { $_.key -eq 'consultation' -and $_.deployable -ne $false }).Count -gt 0
    $consultationAuthorized = $false
    if ($TerraformVarsPath -and (Test-Path -LiteralPath $TerraformVarsPath)) {
        $configurationRaw = Get-Content -LiteralPath $TerraformVarsPath -Raw
        try {
            $configuration = $configurationRaw | ConvertFrom-Json
            $deployment = if ($configuration.deployment) { $configuration.deployment } else { $configuration }
            $consultationAuthorized = $deployment.consultation_deployable -eq $true
        } catch {
            $consultationAuthorized = $configurationRaw -match '(?m)^\s*consultation_deployable\s*=\s*true\s*$'
        }
    } elseif ($catalogConsultation) {
        throw 'Consultation is deployable in the catalog but its authorized deployment configuration is unavailable.'
    }
    @($catalog.services | Where-Object {
        $_.deployable -ne $false -and ($_.key -ne 'consultation' -or $consultationAuthorized)
    } | ForEach-Object { $_.key })
}

function Get-QaBaseline {
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) {
        return [pscustomobject]@{ state = 'unknown'; reason = 'GitHub CLI is unavailable.' }
    }

    $deployments = & gh api 'repos/{owner}/{repo}/deployments?environment=qa-application-release&per_page=100' 2>$null
    if ($LASTEXITCODE -ne 0 -or -not $deployments) {
        return [pscustomobject]@{ state = 'unknown'; reason = 'GitHub deployment history is unavailable.' }
    }

    foreach ($deployment in (($deployments -join "`n") | ConvertFrom-Json | Sort-Object created_at -Descending)) {
        $statuses = & gh api "repos/{owner}/{repo}/deployments/$($deployment.id)/statuses?per_page=1" 2>$null
        if ($LASTEXITCODE -ne 0 -or -not $statuses) { continue }
        $status = (($statuses -join "`n") | ConvertFrom-Json | Select-Object -First 1)
        if ($status.state -eq 'success' -and $deployment.payload -and $deployment.sha -match '^[a-f0-9]{40}$') {
            $payload = if ($deployment.payload -is [string]) { $deployment.payload | ConvertFrom-Json } else { $deployment.payload }
            return [pscustomobject]@{
                state = 'available'
                id = $deployment.id
                ref = $deployment.ref
                sha = $deployment.sha
                changedServices = @($payload.services)
                images = $payload.images
            }
        }
    }

    return [pscustomobject]@{ state = 'unknown'; reason = 'No successful QA application baseline was found.' }
}

function Get-QaCurrentTaskIps {
    param([string]$ServiceName)
    $taskArns = Invoke-AwsJson $QaProfile @(
        'ecs', 'list-tasks', '--cluster', $ClusterName, '--service-name', $ServiceName,
        '--desired-status', 'RUNNING', '--query', 'taskArns[]', '--output', 'json'
    )
    if (@($taskArns).Count -eq 0) { return @() }
    $arguments = @('ecs', 'describe-tasks', '--cluster', $ClusterName, '--tasks') + @($taskArns) + @(
        '--query', "tasks[].attachments[].details[?name=='privateIPv4Address'].value | []", '--output', 'json'
    )
    @(Invoke-AwsJson $QaProfile $arguments)
}

function Get-QaTargetHealth {
    try {
        $arnsJson = Invoke-AwsText $QaProfile @(
            'ssm', 'get-parameter', '--name', '/alergoassist/qa/alb/target_group_arns',
            '--query', 'Parameter.Value', '--output', 'text'
        )
    } catch { return @() }
    $parsedArns = $arnsJson | ConvertFrom-Json
    $groups = if ($parsedArns -is [System.Management.Automation.PSCustomObject]) {
        @($parsedArns.PSObject.Properties | ForEach-Object { [pscustomobject]@{ service = $_.Name; arn = $_.Value } })
    } else {
        @($parsedArns | ForEach-Object { [pscustomobject]@{ service = $null; arn = $_ } })
    }
    foreach ($group in $groups) {
        $targetGroupArn = $group.arn
        $health = Invoke-AwsJson $QaProfile @(
            'elbv2', 'describe-target-health', '--target-group-arn', $targetGroupArn,
            '--query', 'TargetHealthDescriptions[].{id:Target.Id,state:TargetHealth.State,reason:TargetHealth.Reason}', '--output', 'json'
        )
        $currentIps = if ($group.service) { Get-QaCurrentTaskIps $group.service } else { @() }
        $currentTargets = if ($currentIps.Count -gt 0) { @($health | Where-Object { $currentIps -contains $_.id }) } else { @() }
        [pscustomobject]@{
            service = $group.service
            targetGroupArn = $targetGroupArn
            targets = @($health)
            currentTaskIps = @($currentIps)
            healthy = $currentIps.Count -gt 0 -and $currentTargets.Count -eq $currentIps.Count -and @($currentTargets | Where-Object { $_.state -ne 'healthy' }).Count -eq 0
        }
    }
}

function Compare-QaBaseline {
    param([object]$Baseline, [object[]]$Services)

    if ($Baseline.state -ne 'available') {
        return [pscustomobject]@{ state = 'unknown'; reason = $Baseline.reason }
    }

    $expectedServices = @(Get-ExpectedServices)
    if ($null -eq $Baseline.images) {
        return [pscustomobject]@{ state = 'diverged'; reason = 'The successful baseline does not contain an image inventory.' }
    }
    $baselineKeys = @($Baseline.images.PSObject.Properties.Name | Sort-Object)
    if ($baselineKeys.Count -ne $expectedServices.Count -or
        (Compare-Object $baselineKeys (@($expectedServices | Sort-Object)) -SyncWindow 0)) {
        return [pscustomobject]@{ state = 'diverged'; reason = 'The baseline image inventory is incomplete or does not match the authorized QA catalog.'; expected = $expectedServices; actual = $baselineKeys }
    }
    foreach ($serviceName in $expectedServices) {
        $image = $Baseline.images.$serviceName
        if ($image.repository -notmatch '^[a-z0-9]+(?:[._/-][a-z0-9]+)*$' -or $image.digest -notmatch '^sha256:[a-f0-9]{64}$') {
            return [pscustomobject]@{ state = 'diverged'; reason = "The baseline image contract is invalid for '$serviceName'." }
        }
    }
    $comparisons = foreach ($serviceName in $expectedServices) {
        $service = @($Services | Where-Object { $_.name -eq $serviceName }) | Select-Object -First 1
        if ($null -eq $service) {
            [pscustomobject]@{ service = $serviceName; expectedDigest = $Baseline.images.$serviceName.digest; currentDigest = $null; matches = $false }
            continue
        }
        $expected = $Baseline.images.$($service.name)
        if ($null -eq $expected) {
            [pscustomobject]@{ service = $service.name; expectedDigest = $null; currentDigest = $null; matches = $false }
            continue
        }
        if ([string]::IsNullOrWhiteSpace($service.taskDefinition)) {
            [pscustomobject]@{ service = $serviceName; expectedDigest = $expected.digest; currentDigest = $null; matches = $false }
            continue
        }
        $currentImage = Invoke-AwsText $QaProfile @(
            'ecs', 'describe-task-definition', '--task-definition', $service.taskDefinition,
            '--query', "taskDefinition.containerDefinitions[?name=='$($service.name)'].image | [0]", '--output', 'text'
        )
        $currentDigest = if ($currentImage -match '@(sha256:[a-f0-9]{64})$') { $Matches[1] } else { $null }
        [pscustomobject]@{
            service = $service.name
            expectedDigest = $expected.digest
            currentDigest = $currentDigest
            matches = ($currentImage -eq "$SharedAccountId.dkr.ecr.$Region.amazonaws.com/$($expected.repository)@$($expected.digest)")
        }
    }

    [pscustomobject]@{
        state = if (@($comparisons).Count -eq $expectedServices.Count -and (@($comparisons | Where-Object { -not $_.matches }).Count -eq 0)) { 'consistent' } else { 'diverged' }
        services = @($comparisons)
    }
}

function Get-QaStatus {
    Assert-AwsAccount $QaProfile $QaAccountId
    Assert-AwsAccount $SharedProfile $SharedAccountId

    $bastion = Get-InstanceState $SharedProfile $BastionInstanceId
    $directory = Get-InstanceState $SharedProfile $ActiveDirectoryInstanceId
    $rds = Invoke-AwsJson $QaProfile @(
        'rds', 'describe-db-instances', '--db-instance-identifier', $RdsIdentifier,
        '--query', 'DBInstances[0].{identifier:DBInstanceIdentifier,status:DBInstanceStatus,endpoint:Endpoint.Address}',
        '--output', 'json'
    )
    $asg = Invoke-AwsJson $QaProfile @(
        'autoscaling', 'describe-auto-scaling-groups', '--auto-scaling-group-names', $AutoScalingGroupName,
        '--query', 'AutoScalingGroups[0].{name:AutoScalingGroupName,min:MinSize,desired:DesiredCapacity,max:MaxSize,instances:length(Instances),healthy:length(Instances[?HealthStatus==`Healthy`])}',
        '--output', 'json'
    )
    $cluster = Invoke-AwsJson $QaProfile @(
        'ecs', 'describe-clusters', '--clusters', $ClusterName,
        '--query', 'clusters[0].{name:clusterName,status:status,running:runningTasksCount,pending:pendingTasksCount,instances:registeredContainerInstancesCount}',
        '--output', 'json'
    )
    $services = Get-QaServices
    $vpcId = $null
    try { $vpcId = Invoke-AwsText $QaProfile @('ssm', 'get-parameter', '--name', '/alergoassist/qa/network/vpc_id', '--query', 'Parameter.Value', '--output', 'text') } catch { }
    $nat = if ($vpcId) {
        Invoke-AwsJson $QaProfile @(
            'ec2', 'describe-nat-gateways', '--filter', "Name=vpc-id,Values=$vpcId",
            '--query', 'NatGateways[].{id:NatGatewayId,state:State}', '--output', 'json'
        )
    } else { @() }
    $loadBalancers = Invoke-AwsJson $QaProfile @(
        'elbv2', 'describe-load-balancers',
        '--query', 'LoadBalancers[?Scheme==`internal` && starts_with(LoadBalancerName, `alergoassist-qa`)].{name:LoadBalancerName,state:State.Code,scheme:Scheme,arn:LoadBalancerArn}', '--output', 'json'
    )

    $baseline = Get-QaBaseline
    $baselineComparison = Compare-QaBaseline $baseline $services
    $targetHealth = Get-QaTargetHealth
    $expectedServices = @(Get-ExpectedServices)
    $serviceHealthy = @($services).Count -eq $expectedServices.Count -and @($services | Where-Object {
        $_.status -eq 'ACTIVE' -and $_.desired -gt 0 -and $_.running -eq $_.desired -and $_.pending -eq 0
    }).Count -eq @($services).Count
    $capacityHealthy = $null -ne $asg -and $asg.healthy -ge $asg.desired -and $asg.instances -le $asg.max
    $runtimeInactive = (@($services).Count -eq 0 -or @($services | Where-Object { $_.desired -gt 0 -or $_.running -gt 0 }).Count -eq 0) -and
        ($null -eq $asg -or ($asg.desired -eq 0 -and $asg.instances -eq 0)) -and
        ($null -eq $cluster -or ($cluster.running -eq 0 -and $cluster.pending -eq 0 -and $cluster.instances -eq 0))
    $runtimeTransitioning = ($null -ne $asg -and (($asg.desired -eq 0 -and $asg.instances -gt 0) -or ($asg.desired -gt 0 -and $asg.instances -lt $asg.desired))) -or
        @($services | Where-Object { $_.desired -ne $_.running -or $_.pending -gt 0 }).Count -gt 0 -or
        ($null -ne $cluster -and $cluster.pending -gt 0)
    $overallState = if ($runtimeInactive) {
        'inactive'
    } elseif ($bastion.state -eq 'running' -and $directory.state -eq 'running' -and
        $rds.status -eq 'available' -and $cluster.status -eq 'ACTIVE' -and $serviceHealthy -and $capacityHealthy -and
        @($targetHealth).Count -gt 0 -and @($targetHealth | Where-Object { -not $_.healthy }).Count -eq 0 -and
        $baseline.state -eq 'available' -and $baselineComparison.state -eq 'consistent') {
        'operational'
    } elseif ($runtimeTransitioning) {
        'transitional'
    } elseif ($null -eq $bastion -or $null -eq $directory -or $null -eq $rds -or $null -eq $cluster) {
        'unknown'
    } else {
        'partial'
    }
    [pscustomobject]@{
        operation = 'Status'
        state = $overallState
        accounts = [pscustomobject]@{ qa = $QaAccountId; shared = $SharedAccountId; region = $Region }
        bastion = $bastion
        activeDirectory = $directory
        rds = $rds
        ecs = [pscustomobject]@{ cluster = $cluster; services = $services }
        autoScaling = $asg
        natGateways = @($nat)
        internalLoadBalancers = @($loadBalancers)
        targetHealth = @($targetHealth)
        expectedServices = $expectedServices
        baseline = $baseline
        baselineComparison = $baselineComparison
    }
}

function Get-OperatorPublicIp {
    $ip = (Invoke-RestMethod -Uri 'https://checkip.amazonaws.com' -Method Get).ToString().Trim()
    if ($ip -notmatch '^(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)$') {
        throw 'The operator public address service did not return a valid IPv4 address.'
    }
    $ip
}

function Get-SshRuleContract {
    $rule = Invoke-AwsJson $SharedProfile @(
        'ec2', 'describe-security-group-rules', '--security-group-rule-ids', $SshSecurityGroupRuleId,
        '--query', 'SecurityGroupRules[0].{group:GroupId,egress:IsEgress,protocol:IpProtocol,from:FromPort,to:ToPort,cidr:CidrIpv4,description:Description}', '--output', 'json'
    )
    if ($null -eq $rule -or $rule.group -ne $BastionSecurityGroupId -or $rule.egress -ne $false -or
        $rule.protocol -ne 'tcp' -or $rule.from -ne 22 -or $rule.to -ne 22) {
        throw 'The SSH rule does not match the approved ingress TCP/22 contract.'
    }
    $rule
}

function Invoke-QaOperationLockScript {
    param([string[]]$Arguments)

    $previousProfile = $env:AWS_PROFILE
    $previousRegion = $env:AWS_REGION
    try {
        $env:AWS_PROFILE = $QaProfile
        $env:AWS_REGION = $Region
        & pwsh -NoProfile -File (Join-Path $PSScriptRoot 'qa-operation-lock.ps1') @Arguments 2>&1
        if ($LASTEXITCODE -ne 0) { throw "QA operation lock process failed (exit $LASTEXITCODE)." }
    } finally {
        if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
        if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
    }
}

function Invoke-Terraform {
    param([string[]]$Arguments)
    $output = & terraform @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        $exitCode = $LASTEXITCODE
        $output | ForEach-Object { Write-Host $_ }
        throw "Terraform operation failed (exit $exitCode): $($Arguments[0..1] -join ' ')"
    }
    $output
}

function Test-PersistentPlanChange {
    param([object]$Change)
    $address = [string]$Change.address
    $persistent = @('aws_db_instance', 'aws_secretsmanager_secret', 'aws_s3_bucket', 'aws_vpc', 'aws_subnet',
        'aws_route_table', 'aws_route', 'aws_vpc_peering_connection', 'aws_vpc_peering_connection_accepter',
        'aws_ecr_repository', 'aws_acm_certificate', 'aws_route53_zone', 'aws_route53_record',
        'aws_security_group', 'aws_security_group_rule', 'aws_vpc_security_group_ingress_rule', 'aws_vpc_security_group_egress_rule')
    $persistent | Where-Object { $Change.type -eq $_ -or $address -match "\.$($_)\b|$($_)\." }
}

function Test-OperationalTransitionAddress {
    param([string]$Address)
    $patterns = @(
        '^module\.platform\.terraform_data\.contract$',
        '^module\.environment(?:\.module\.app_cluster)?\.terraform_data\.guardrails$',
        '^module\.environment(?:\.module\.[^.]+)*\.aws_ecs_(?:service|task_definition)\.app\["[^"]+"\]$',
        '^module\.environment(?:\.module\.app_cluster)?\.aws_(?:autoscaling_group\.this|launch_template\.this|ecs_capacity_provider\.this)\[0\]$',
        '^module\.environment\.module\.load_balancer\.aws_(?:lb\.app|lb_listener\.(?:internal_discovery|qa_discovery|https)|lb_target_group\.app)',
        '^module\.environment\.module\.load_balancer\.aws_(?:security_group\.alb|vpc_security_group_(?:egress_rule\.alb_to_app|ingress_rule\.app_from_alb))',
        '^module\.environment\.aws_vpc_security_group_(?:ingress_rule\.(?:alb_from_bastion|alb_from_patient|alb_from_service)|egress_rule\.(?:patient_to_alb|service_to_alb))',
        '^module\.environment\.aws_route53_record\.discovery\["[^"]+"\]$',
        '^module\.environment\.module\.security\.aws_vpc_security_group_egress_rule\.internet_https\["(?:appointment|consultation|identity|patient)"\]$',
        '^module\.environment\.module\.parameters\.aws_ssm_parameter\.contract\["(?:runtime/qa_mode|ecs/(?:cluster_name|capacity_provider_name|autoscaling_group_name)|alb/(?:arn|dns_name|target_group_arns))"\]$',
        '^module\.environment\.module\.network\.aws_(?:nat_gateway\.this|eip\.nat|route\.(?:nat|public_nat_default)|route_table\.public_nat|route_table_association\.public_nat|subnet\.public_nat|internet_gateway\.nat)',
        '^module\.environment\.aws_(?:vpc_endpoint\.s3|vpc_security_group_(?:egress_rule\.app_to_s3))'
    )
    @($patterns | Where-Object { $Address -match $_ }).Count -gt 0
}

function Test-ApprovedPlan {
    param([string]$PlanJsonPath, [ValidateSet('active', 'inactive')][string]$Mode)
    $plan = Get-Content -LiteralPath $PlanJsonPath -Raw | ConvertFrom-Json
    foreach ($change in @($plan.resource_changes | Where-Object { $_.mode -eq 'managed' -and $_.change.actions -notcontains 'no-op' -and $_.change.actions -notcontains 'read' })) {
        $actions = [string]($change.change.actions -join ',')
        $operational = Test-OperationalTransitionAddress $change.address
        if (-not $operational) { throw "The plan changes protected or unapproved resource '$($change.address)' in QA $Mode." }
        if ($change.type -eq 'aws_ecs_task_definition') { throw "Terraform cannot change CD-owned ECS task definitions during a QA transition: $($change.address)" }
        if ($Mode -eq 'active' -and $actions -notin @('create', 'update')) { throw "QA active cannot delete or replace '$($change.address)'." }
        if ($Mode -eq 'inactive' -and $actions -notin @('create', 'update', 'delete')) { throw "QA inactive contains an unsafe transition for '$($change.address)'." }
        if ($Mode -eq 'inactive' -and $actions -eq 'delete' -and $change.type -eq 'aws_ecs_task_definition') { throw "QA inactive cannot remove an ECS task definition owned by the bootstrap: $($change.address)" }
        if ($Mode -eq 'inactive' -and $actions -eq 'delete' -and $change.type -eq 'aws_ecs_service' -and $change.change.before.desired_count -ne 0) { throw "QA inactive cannot remove a running ECS service: $($change.address)" }
        if ($Mode -eq 'inactive' -and $actions -eq 'delete' -and $change.type -eq 'aws_autoscaling_group' -and ($change.change.before.desired_capacity -ne 0 -or $change.change.before.min_size -ne 0)) { throw "QA inactive cannot remove a non-zero ASG: $($change.address)" }
    }
}

function New-QaTerraformPlan {
    param([ValidateSet('active', 'inactive')][string]$Mode)
    if (-not $TerraformVarsPath -or -not (Test-Path -LiteralPath $TerraformVarsPath)) { throw 'A real QA deployment tfvars path is required.' }
    if ($TerraformStateBucket -ne 'alergoassist-tfstate-072800617177' -or
        $TerraformStateKey -ne 'alergoassist/qa-v2/platform.tfstate') {
        throw 'The Terraform backend must be the authorized QA bucket and key.'
    }
    $sourceRaw = Get-Content -LiteralPath $TerraformVarsPath -Raw
    $source = $null
    $isJson = $true
    try { $source = $sourceRaw | ConvertFrom-Json } catch { $isJson = $false }
    $deployment = if ($isJson -and $source.deployment) { $source.deployment } elseif ($isJson) { $source } else { $null }
    if ($isJson -and ($deployment.runtime -ne 'ec2' -or ($Mode -eq 'active' -and $deployment.start_ec2 -ne $true) -or
        ($Mode -eq 'inactive' -and $deployment.start_ec2 -notin @($true, $false)))) {
        throw 'The QA configuration must explicitly use runtime=ec2; active mode requires start_ec2=true and inactive mode must declare start_ec2.'
    }
    if (-not $isJson -and ($sourceRaw -notmatch '(?m)^\s*runtime\s*=\s*"ec2"\s*$' -or
        $sourceRaw -notmatch '(?m)^\s*start_ec2\s*=\s*true\s*$')) {
        throw 'The HCL QA configuration must explicitly declare runtime="ec2" and start_ec2=true.'
    }
    $baseline = Get-QaBaseline
    if ($baseline.state -ne 'available' -or $null -eq $baseline.images) { throw 'A complete successful QA baseline is required before changing runtime capacity.' }
    $expectedServices = @(Get-ExpectedServices)
    $baselineKeys = @($baseline.images.PSObject.Properties.Name | Sort-Object)
    $expectedKeys = @($expectedServices | Sort-Object)
    if ($baselineKeys.Count -ne $expectedKeys.Count -or (Compare-Object $baselineKeys $expectedKeys -SyncWindow 0)) {
        throw 'The successful QA baseline does not contain exactly the authorized deployable service image set.'
    }
    foreach ($serviceName in $expectedServices) {
        $image = $baseline.images.$serviceName
        if ($image.repository -notmatch '^[a-z0-9]+(?:[._/-][a-z0-9]+)*$' -or $image.digest -notmatch '^sha256:[a-f0-9]{64}$') {
            throw "The successful QA baseline has an invalid immutable image contract for '$serviceName'."
        }
    }
    $temporary = Join-Path ([IO.Path]::GetTempPath()) ("alergoassist-qa-$([guid]::NewGuid())")
    New-Item -ItemType Directory -Path $temporary -Force | Out-Null
    try {
        $varsFile = Join-Path $temporary $(if ($isJson) { 'qa.tfvars.json' } else { 'qa.tfvars' })
        $planFile = Join-Path $temporary 'qa.tfplan'
        $planJson = Join-Path $temporary 'plan.json'
        if ($isJson) {
            $deployment.images = $baseline.images
            $deployment.qa_mode = $Mode
            if ($source.deployment) { $source.deployment = $deployment; $variables = $source } else { $variables = $source; $variables.deployment = $deployment }
            $variables | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $varsFile -Encoding utf8NoBOM
        } else {
            $declaredImages = @{}
            foreach ($serviceName in $expectedServices) {
                $match = [regex]::Match($sourceRaw, ('(?ms)^\s*' + [regex]::Escape($serviceName) + '\s*=\s*\{.*?repository\s*=\s*"([^"]+)".*?digest\s*=\s*"(sha256:[a-f0-9]{64})".*?\}'))
                if (-not $match.Success) { throw "The HCL QA configuration has no immutable image contract for '$serviceName'." }
                $declaredImages[$serviceName] = [pscustomobject]@{ repository = $match.Groups[1].Value; digest = $match.Groups[2].Value }
            }
            $sourceForPlan = $sourceRaw
            foreach ($serviceName in $expectedServices) {
                $image = $baseline.images.$serviceName
                $imagePattern = ('(?ms)(^\s*' + [regex]::Escape($serviceName) + '\s*=\s*\{.*?repository\s*=\s*)"[^"]+"(.*?digest\s*=\s*)"sha256:[a-f0-9]{64}"')
                $imageReplacement = ('$1"' + $image.repository + '"$2"' + $image.digest + '"')
                $sourceForPlan = [regex]::Replace($sourceForPlan, $imagePattern, $imageReplacement)
            }
            $sourceForPlan = $sourceForPlan -replace '(?m)^(\s*qa_mode\s*=\s*)"[^"]+"\s*$', ('$1"' + $Mode + '"')
            $sourceForPlan | Set-Content -LiteralPath $varsFile -Encoding utf8NoBOM
        }
        $previousProfile = $env:AWS_PROFILE
        $previousRegion = $env:AWS_REGION
        $env:AWS_PROFILE = $QaProfile
        $env:AWS_REGION = $Region
        Invoke-Terraform @("-chdir=$TerraformRoot", 'init', '-reconfigure', '-input=false', '-lockfile=readonly', "-backend-config=bucket=$TerraformStateBucket", "-backend-config=key=$TerraformStateKey") | Out-Null
        $planOutput = Invoke-Terraform @("-chdir=$TerraformRoot", 'plan', '-input=false', '-no-color', "-var-file=$varsFile", "-out=$planFile")
        $planOutput | ForEach-Object { Write-Host $_ }
        Invoke-Terraform @("-chdir=$TerraformRoot", 'show', '-json', $planFile) | Set-Content -LiteralPath $planJson -Encoding utf8NoBOM
        Test-ApprovedPlan $planJson $Mode
        [pscustomobject]@{ directory = $temporary; plan = $planFile; planJson = $planJson; mode = $Mode; baselineId = $baseline.id; images = $baseline.images; changes = @((Get-Content $planJson -Raw | ConvertFrom-Json).resource_changes | Where-Object { $_.change.actions -notcontains 'no-op' -and $_.change.actions -notcontains 'read' }) }
    } catch { Remove-Item -LiteralPath $temporary -Recurse -Force -ErrorAction SilentlyContinue; throw }
    finally {
        if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
        if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
    }
}

function Ensure-SshRule {
    $rule = Get-SshRuleContract
    $operatorIp = Get-OperatorPublicIp
    if ($rule.cidr -eq "$operatorIp/32") { return $false }
    if (-not $Apply) { Write-Output "SSH rule would be restricted to the current operator /32; no AWS change was made."; return $false }
    $description = if ($rule.description) { $rule.description } else { 'Operator SSH access' }
    $securityGroupRule = [ordered]@{
        SecurityGroupRuleId = $SshSecurityGroupRuleId
        SecurityGroupRule = [ordered]@{ IpProtocol = 'tcp'; FromPort = 22; ToPort = 22; CidrIpv4 = "$operatorIp/32"; Description = $description }
    }
    $ruleJson = @($securityGroupRule | ConvertTo-Json -Compress -Depth 5)
    Invoke-AwsJson $SharedProfile @('ec2', 'modify-security-group-rules', '--group-id', $BastionSecurityGroupId,
        '--security-group-rules', $ruleJson, '--output', 'json') | Out-Null
    $updatedRule = Get-SshRuleContract
    if ($updatedRule.cidr -ne "$operatorIp/32") { throw 'The SSH rule did not converge to the current operator /32.' }
    $true
}

function Remove-QaPlanArtifacts {
    param([object]$Plan)
    if ($Plan -and $Plan.directory -and (Test-Path -LiteralPath $Plan.directory)) {
        Remove-Item -LiteralPath $Plan.directory -Recurse -Force -ErrorAction SilentlyContinue
    }
}

function Acquire-QaOperationLock {
    param([ValidateSet('Start', 'Stop')][string]$Operation)
    $token = [guid]::NewGuid().ToString()
    $raw = Invoke-QaOperationLockScript @('-Action', 'Acquire', '-Bucket', $TerraformStateBucket, '-Key', $OperationLockKey, '-Token', $token, '-Operation', $Operation, '-Origin', 'powershell', '-RunId', $PID)
    $lock = ($raw -join [Environment]::NewLine) | ConvertFrom-Json
    if ([string]::IsNullOrWhiteSpace([string]$lock.token) -or
        [string]::IsNullOrWhiteSpace([string]$lock.version_id) -or
        [string]::IsNullOrWhiteSpace([string]$lock.etag)) {
        throw 'QA operation lock acquisition returned incomplete metadata; no AWS mutation was started.'
    }
    $lock
}

function Release-QaOperationLock {
    param([object]$Lock)
    if ($null -eq $Lock) { return }
    try {
        Invoke-QaOperationLockScript @('-Action', 'Release', '-Bucket', $TerraformStateBucket, '-Key', $OperationLockKey, '-Token', $Lock.token, '-VersionId', $Lock.version_id, '-ETag', $Lock.etag) | Out-Null
    } catch { Write-Error 'QA operation lock could not be released; use Inspect and explicit Recover.' }
}

function Start-QaLab {
    Assert-AwsAccount $QaProfile $QaAccountId
    Assert-AwsAccount $SharedProfile $SharedAccountId
    $lock = $null
    try {
        if ($Apply) { $lock = Acquire-QaOperationLock 'Start' }
        $plan = New-QaTerraformPlan 'active'
        if (-not $Apply) { Write-Output ("QA START plan valid for baseline {0}: {1} actionable change(s). No AWS mutation was performed." -f $plan.baselineId, @($plan.changes).Count); Remove-QaPlanArtifacts $plan; return }
        Ensure-SshRule | Out-Null
        $bastion = Get-InstanceState $SharedProfile $BastionInstanceId
        $directory = Get-InstanceState $SharedProfile $ActiveDirectoryInstanceId
        $toStart = @($bastion, $directory) | Where-Object { $_.state -eq 'stopped' }
        if ($toStart.Count -gt 0 -and -not $StartSharedDependencies) { throw 'Shared Bastion or Active Directory is stopped; rerun with -StartSharedDependencies only after confirming no other consumer depends on Shared.' }
        if ($toStart.Count -gt 0) { Invoke-AwsJson $SharedProfile @('ec2', 'start-instances', '--instance-ids', ($toStart.id), '--output', 'json') | Out-Null; Invoke-AwsJson $SharedProfile @('ec2', 'wait', 'instance-running', '--instance-ids', ($toStart.id)) | Out-Null }
        $rds = Invoke-AwsText $QaProfile @('rds', 'describe-db-instances', '--db-instance-identifier', $RdsIdentifier, '--query', 'DBInstances[0].DBInstanceStatus', '--output', 'text')
        if ($rds -eq 'stopped') { Invoke-AwsJson $QaProfile @('rds', 'start-db-instance', '--db-instance-identifier', $RdsIdentifier, '--output', 'json') | Out-Null; Invoke-AwsJson $QaProfile @('rds', 'wait', 'db-instance-available', '--db-instance-identifier', $RdsIdentifier) | Out-Null }
        $applyOutput = Invoke-Terraform @("-chdir=$TerraformRoot", 'apply', '-input=false', '-no-color', '-auto-approve', $plan.plan)
        $applyOutput | ForEach-Object { Write-Host $_ }
        Write-Output 'QA START applied through Terraform; run Status and functional checks before declaring it operational.'
    } finally { Remove-QaPlanArtifacts $plan; Release-QaOperationLock $lock }
}

function Stop-QaLab {
    Assert-AwsAccount $QaProfile $QaAccountId
    $lock = $null
    try {
        if ($Apply) { $lock = Acquire-QaOperationLock 'Stop' }
        $plan = New-QaTerraformPlan 'inactive'
        if (-not $Apply) { Write-Output ("QA STOP plan valid for baseline {0}: {1} actionable change(s). No AWS mutation was performed." -f $plan.baselineId, @($plan.changes).Count); Remove-QaPlanArtifacts $plan; return }
        $applyOutput = Invoke-Terraform @("-chdir=$TerraformRoot", 'apply', '-input=false', '-no-color', '-auto-approve', $plan.plan)
        $applyOutput | ForEach-Object { Write-Host $_ }
        $deadline = (Get-Date).AddMinutes(10)
        do { $status = Get-QaStatus; if (@($status.ecs.services | Where-Object { $_.desired -gt 0 -or $_.running -gt 0 }).Count -eq 0 -and $status.autoScaling.desired -eq 0) { break }; Start-Sleep -Seconds 15 } while ((Get-Date) -lt $deadline)
        if (@($status.ecs.services | Where-Object { $_.desired -gt 0 -or $_.running -gt 0 }).Count -gt 0 -or $status.autoScaling.desired -ne 0) { throw 'QA STOP did not reach zero ECS and ASG capacity within the bounded wait.' }
        if ($StopRds) {
            $rds = Invoke-AwsText $QaProfile @('rds', 'describe-db-instances', '--db-instance-identifier', $RdsIdentifier, '--query', 'DBInstances[0].DBInstanceStatus', '--output', 'text')
            if ($rds -eq 'available') { Invoke-AwsJson $QaProfile @('rds', 'stop-db-instance', '--db-instance-identifier', $RdsIdentifier, '--output', 'json') | Out-Null; Invoke-AwsJson $QaProfile @('rds', 'wait', 'db-instance-stopped', '--db-instance-identifier', $RdsIdentifier) | Out-Null }
            $rdsFinal = Invoke-AwsText $QaProfile @('rds', 'describe-db-instances', '--db-instance-identifier', $RdsIdentifier, '--query', 'DBInstances[0].DBInstanceStatus', '--output', 'text')
            if ($rdsFinal -ne 'stopped') { throw 'RDS did not reach stopped state after the bounded stop operation.' }
        }
        Write-Output 'QA STOP applied through Terraform; persistent data, secrets, ECR, networking and Shared resources were preserved.'
    } finally { Remove-QaPlanArtifacts $plan; Release-QaOperationLock $lock }
}

switch ($Operation) {
    'Status' { Get-QaStatus | ConvertTo-Json -Depth 10 }
    'Start' { Start-QaLab }
    'Stop' { Stop-QaLab }
}
