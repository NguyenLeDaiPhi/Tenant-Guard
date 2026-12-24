[CmdletBinding()]
param(
    [switch]$ConfirmReconciliation
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$Namespace = "tenantguard-app"
$PostgresPod = "postgres-0"

function Stop-WithMessage {
    param([Parameter(Mandatory = $true)][string]$Message)
    throw $Message
}

function Invoke-KubectlChecked {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $output = & kubectl @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "kubectl failed. $($output -join [Environment]::NewLine)"
    }
    return $output
}

function Assert-MinikubeTarget {
    $null = Get-Command minikube -ErrorAction Stop
    $null = Get-Command kubectl -ErrorAction Stop

    $statusOutput = & minikube status -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "Minikube status could not be read. Start Minikube and rerun."
    }

    try {
        $status = (($statusOutput -join [Environment]::NewLine) | ConvertFrom-Json -ErrorAction Stop)
    }
    catch {
        Stop-WithMessage "Minikube returned invalid status data."
    }

    if ($status.Host -ne "Running" -or $status.Kubelet -ne "Running" -or $status.APIServer -ne "Running") {
        Stop-WithMessage "Minikube host, kubelet, and API server must all be Running."
    }

    $contextOutput = & kubectl config current-context 2>$null
    if ($LASTEXITCODE -ne 0 -or ($contextOutput -join "").Trim() -ne "minikube") {
        Stop-WithMessage "kubectl current-context must be 'minikube'."
    }
}

function Assert-PostgresPodReady {
    $ready = Invoke-KubectlChecked -Arguments @(
        "get", "pod", $PostgresPod, "-n", $Namespace,
        "-o", "jsonpath={.status.containerStatuses[0].ready}"
    )

    if (($ready -join "").Trim() -ne "true") {
        Stop-WithMessage "PostgreSQL pod '$PostgresPod' is not Ready."
    }
}

function Assert-SecretKeys {
    param(
        [Parameter(Mandatory = $true)][string]$SecretName,
        [Parameter(Mandatory = $true)][string[]]$Keys
    )

    foreach ($key in $Keys) {
        $value = Invoke-KubectlChecked -Arguments @(
            "get", "secret", $SecretName, "-n", $Namespace,
            "-o", "jsonpath={.data.$key}"
        )
        if ([string]::IsNullOrWhiteSpace(($value -join ""))) {
            Stop-WithMessage "Secret '$SecretName' is missing key '$key' or its value is empty."
        }
    }
}

function Get-ExistingRoleNames {
    $query = 'SELECT rolname FROM pg_roles WHERE rolname IN (''auth_service_app'',''tenant_service'',''tenant_service_migrator'',''order_service'',''order_service_migrator'') ORDER BY rolname'
    $command = "psql -U postgres -d tenantguard -tAc `"$query`""
    $output = Invoke-KubectlChecked -Arguments @(
        "exec", $PostgresPod, "-n", $Namespace, "--", "sh", "-lc", $command
    )
    return @($output | ForEach-Object { ([string]$_).Trim() } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
}

function Assert-RoleAuthentication {
    param(
        [Parameter(Mandatory = $true)][string]$Role,
        [Parameter(Mandatory = $true)][string]$PasswordVariable
    )

    $command = 'PGPASSWORD="$' + $PasswordVariable + '" psql -h 127.0.0.1 -U ' + $Role + ' -d tenantguard -tAc "SELECT 1"'
    $output = Invoke-KubectlChecked -Arguments @(
        "exec", $PostgresPod, "-n", $Namespace, "--", "sh", "-lc", $command
    )
    if (($output -join "").Trim() -ne "1") {
        Stop-WithMessage "Authentication validation failed for role '$Role'."
    }
    Write-Host "Authentication succeeded for role $Role."
}

try {
    Assert-MinikubeTarget

    $namespaceOutput = & kubectl get namespace $Namespace --ignore-not-found -o name 2>$null
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace(($namespaceOutput -join ""))) {
        Stop-WithMessage "Namespace '$Namespace' does not exist."
    }

    Assert-PostgresPodReady

    Assert-SecretKeys -SecretName "tenant-service-db-credentials" -Keys @(
        "TENANT_DB_USERNAME",
        "TENANT_DB_PASSWORD",
        "TENANT_MIGRATION_USERNAME",
        "TENANT_MIGRATION_PASSWORD"
    )
    Assert-SecretKeys -SecretName "order-service-credentials" -Keys @(
        "ORDER_DB_USERNAME",
        "ORDER_DB_PASSWORD",
        "ORDER_MIGRATION_USERNAME",
        "ORDER_MIGRATION_PASSWORD"
    )
    Assert-SecretKeys -SecretName "auth-service-db-credentials" -Keys @(
        "DB_USERNAME",
        "DB_PASSWORD"
    )

    $existingRoles = @(Get-ExistingRoleNames)
    $requiredRoles = @("auth_service_app", "tenant_service", "tenant_service_migrator", "order_service", "order_service_migrator")
    $missingRoles = @($requiredRoles | Where-Object { $_ -notin $existingRoles })

    if ($missingRoles.Count -eq 0) {
        Write-Host "All application and migration roles already exist. Validating current Kubernetes Secret passwords..."
        Assert-RoleAuthentication -Role "auth_service_app" -PasswordVariable "DB_PASSWORD"
        Assert-RoleAuthentication -Role "tenant_service" -PasswordVariable "TENANT_DB_PASSWORD"
        Assert-RoleAuthentication -Role "tenant_service_migrator" -PasswordVariable "TENANT_MIGRATION_PASSWORD"
        Assert-RoleAuthentication -Role "order_service" -PasswordVariable "ORDER_SERVICE_PASSWORD"
        Assert-RoleAuthentication -Role "order_service_migrator" -PasswordVariable "ORDER_SERVICE_MIGRATION_PASSWORD"
        Write-Host "No PostgreSQL reconciliation is needed."
        exit 0
    }

    Write-Host ("Missing PostgreSQL application/migration roles: {0}" -f ($missingRoles -join ", "))

    if (-not $ConfirmReconciliation) {
        Write-Host "No database changes were made. Rerun with -ConfirmReconciliation after reviewing the existing database state."
        exit 0
    }

    $confirmation = Read-Host "Type RECONCILE to create missing roles and set passwords from the current Kubernetes Secrets"
    if ($confirmation -cne "RECONCILE") {
        Stop-WithMessage "Reconciliation was not confirmed. No database changes were made."
    }

    Write-Host "Running targeted PostgreSQL migration-role reconciliation against the existing PVC..."
    $reconcileCommand = 'psql -U postgres -d tenantguard --set=ON_ERROR_STOP=1 --set=auth_user="$AUTH_DB_USER" --set=auth_password="$AUTH_DB_PASSWORD" --set=tenant_password="$TENANT_DB_PASSWORD" --set=tenant_migration_password="$TENANT_MIGRATION_PASSWORD" --set=order_service_password="$ORDER_SERVICE_PASSWORD" --set=order_service_migration_password="$ORDER_SERVICE_MIGRATION_PASSWORD" --file=/docker-entrypoint-initdb.d/01-reconcile-existing-migration-roles.sql'
    $null = Invoke-KubectlChecked -Arguments @(
        "exec", $PostgresPod, "-n", $Namespace, "--", "sh", "-lc", $reconcileCommand
    )

    $existingRoles = @(Get-ExistingRoleNames)
    foreach ($role in $requiredRoles) {
        if ($role -notin $existingRoles) {
            Stop-WithMessage "PostgreSQL reconciliation did not create role '$role'."
        }
    }

    Assert-RoleAuthentication -Role "auth_service_app" -PasswordVariable "DB_PASSWORD"
    Assert-RoleAuthentication -Role "tenant_service" -PasswordVariable "TENANT_DB_PASSWORD"
    Assert-RoleAuthentication -Role "tenant_service_migrator" -PasswordVariable "TENANT_MIGRATION_PASSWORD"
    Assert-RoleAuthentication -Role "order_service" -PasswordVariable "ORDER_SERVICE_PASSWORD"
    Assert-RoleAuthentication -Role "order_service_migrator" -PasswordVariable "ORDER_SERVICE_MIGRATION_PASSWORD"

    Write-Host "PostgreSQL role reconciliation and authentication validation completed."
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
