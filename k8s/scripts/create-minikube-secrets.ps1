[CmdletBinding()]
param(
    [switch]$ValidateOnly,
    [switch]$ReplaceExisting,
    [switch]$SkipSmtpCredentials
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$Namespace = "tenantguard-app"
$script:SecretsToApply = @()
$script:ExpectedSecretKeys = [ordered]@{
    "postgres-admin-credentials" = @("POSTGRES_PASSWORD")
    "auth-service-db-credentials" = @("DB_USERNAME", "DB_PASSWORD")
    "auth-service-jwt-keys" = @("AUTH_JWT_PRIVATE_KEY_BASE64", "AUTH_JWT_PUBLIC_KEY_BASE64")
    "tenant-service-db-credentials" = @(
        "TENANT_DB_USERNAME",
        "TENANT_DB_PASSWORD",
        "TENANT_MIGRATION_USERNAME",
        "TENANT_MIGRATION_PASSWORD"
    )
    "tenant-internal-service-credentials" = @("TENANT_INTERNAL_SERVICE_TOKEN")
    "tenant-service-rabbitmq-credentials" = @("RABBITMQ_USERNAME", "RABBITMQ_PASSWORD")
    "order-service-credentials" = @(
        "ORDER_DB_USERNAME",
        "ORDER_DB_PASSWORD",
        "ORDER_MIGRATION_USERNAME",
        "ORDER_MIGRATION_PASSWORD",
        "ORDER_INTERNAL_SECRET",
        "RABBITMQ_USERNAME",
        "RABBITMQ_PASSWORD"
    )
    "observability-grafana-credentials" = @("admin-password")
}

function Stop-WithMessage {
    param([Parameter(Mandatory = $true)][string]$Message)
    throw $Message
}

function Invoke-KubectlJson {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $output = & kubectl @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "kubectl failed while checking cluster state. Review the current Minikube context and permissions."
    }

    $jsonText = ($output -join [Environment]::NewLine)
    if ([string]::IsNullOrWhiteSpace($jsonText)) {
        return $null
    }

    try {
        return ($jsonText | ConvertFrom-Json -ErrorAction Stop)
    }
    catch {
        Stop-WithMessage "kubectl returned invalid JSON while checking cluster state."
    }
}

function Assert-MinikubeTarget {
    $null = Get-Command minikube -ErrorAction Stop
    $null = Get-Command kubectl -ErrorAction Stop

    $statusOutput = & minikube status -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "Minikube status could not be read. Start Minikube, then rerun this script."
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
        Stop-WithMessage "kubectl current-context must be 'minikube'. No Secrets were changed."
    }
}

function Ensure-Namespace {
    $namespaceOutput = & kubectl get namespace $Namespace --ignore-not-found -o name 2>$null
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "kubectl could not check namespace '$Namespace'."
    }

    if ([string]::IsNullOrWhiteSpace(($namespaceOutput -join ""))) {
        if ($ValidateOnly) {
            Stop-WithMessage "Namespace '$Namespace' does not exist; ValidateOnly cannot create it."
        }

        $createOutput = & kubectl create namespace $Namespace 2>$null
        if ($LASTEXITCODE -ne 0) {
            Stop-WithMessage "Failed to create namespace '$Namespace'."
        }
        Write-Host "Created namespace $Namespace."
    }
}

function Convert-SecureStringToPlainText {
    param([Parameter(Mandatory = $true)][Security.SecureString]$Value)

    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Value)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    }
    finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

function Read-RequiredSecret {
    param([Parameter(Mandatory = $true)][string]$Prompt)

    $secureValue = Read-Host -Prompt $Prompt -AsSecureString
    if ($null -eq $secureValue -or $secureValue.Length -eq 0) {
        Stop-WithMessage "A required secret value was empty. No Secret manifests have been applied."
    }
    return (Convert-SecureStringToPlainText -Value $secureValue)
}

function Read-RequiredText {
    param(
        [Parameter(Mandatory = $true)][string]$Prompt,
        [Parameter(Mandatory = $true)][string]$DefaultValue
    )

    $value = Read-Host -Prompt "$Prompt [default: $DefaultValue]"
    if ([string]::IsNullOrWhiteSpace($value)) {
        $value = $DefaultValue
    }
    if ([string]::IsNullOrWhiteSpace($value)) {
        Stop-WithMessage "A required value was empty. No Secret manifests have been applied."
    }
    return $value.Trim()
}

function ConvertTo-Base64Value {
    param([Parameter(Mandatory = $true)][string]$Value)

    if ([string]::IsNullOrWhiteSpace($Value)) {
        Stop-WithMessage "Refusing to encode an empty Secret value."
    }
    return [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
}

function Read-DerElement {
    param(
        [Parameter(Mandatory = $true)][byte[]]$Bytes,
        [Parameter(Mandatory = $true)][int]$Offset
    )

    if ($Offset -lt 0 -or $Offset + 2 -gt $Bytes.Length) {
        Stop-WithMessage "JWT key material is not a valid DER-encoded RSA key pair."
    }

    $tag = [int]$Bytes[$Offset]
    $lengthByte = [int]$Bytes[$Offset + 1]
    $cursor = $Offset + 2

    if ($lengthByte -lt 128) {
        $length = $lengthByte
    }
    else {
        $lengthBytes = $lengthByte -band 127
        if ($lengthBytes -lt 1 -or $lengthBytes -gt 4 -or $cursor + $lengthBytes -gt $Bytes.Length) {
            Stop-WithMessage "JWT key material is not a valid DER-encoded RSA key pair."
        }
        $length = 0
        for ($index = 0; $index -lt $lengthBytes; $index++) {
            $length = ($length * 256) + [int]$Bytes[$cursor + $index]
        }
        $cursor += $lengthBytes
    }

    if ($length -lt 0 -or $cursor + $length -gt $Bytes.Length) {
        Stop-WithMessage "JWT key material is not a valid DER-encoded RSA key pair."
    }

    return [pscustomobject]@{
        Tag = $tag
        ContentOffset = $cursor
        Length = $length
        NextOffset = $cursor + $length
    }
}

function Get-RsaModulus {
    param(
        [Parameter(Mandatory = $true)][byte[]]$DerBytes,
        [Parameter(Mandatory = $true)][bool]$IsPrivate
    )

    $rsa = [System.Security.Cryptography.RSA]::Create()

    try {
        $bytesRead = 0

        if ($IsPrivate) {
            $rsa.ImportPkcs8PrivateKey(
                $DerBytes,
                [ref]$bytesRead
            )
        }
        else {
            $rsa.ImportSubjectPublicKeyInfo(
                $DerBytes,
                [ref]$bytesRead
            )
        }

        if ($bytesRead -ne $DerBytes.Length) {
            Stop-WithMessage "JWT key contains unexpected trailing DER data."
        }

        if ($rsa.KeySize -lt 2048) {
            Stop-WithMessage "JWT RSA keys must be at least 2048 bits."
        }

        $parameters = $rsa.ExportParameters($false)

        return [Convert]::ToBase64String($parameters.Modulus)
    }
    catch {
        Stop-WithMessage "Unable to import RSA key: $($_.Exception.Message)"
    }
    finally {
        $rsa.Dispose()
    }
}

function Assert-RsaKeyPair {
    param(
        [Parameter(Mandatory = $true)][string]$PrivateKeyBase64,
        [Parameter(Mandatory = $true)][string]$PublicKeyBase64
    )

    try {
        $privateBytes = [Convert]::FromBase64String($PrivateKeyBase64)
        $publicBytes = [Convert]::FromBase64String($PublicKeyBase64)
    }
    catch {
        Stop-WithMessage "JWT key values must be valid Base64-encoded DER."
    }

    try {
        $privateModulus = Get-RsaModulus -DerBytes $privateBytes -IsPrivate $true
        $publicModulus = Get-RsaModulus -DerBytes $publicBytes -IsPrivate $false
    }
    catch {
        Stop-WithMessage "JWT key validation failed: $($_.Exception.Message)"
    }

    if (-not [string]::Equals($privateModulus, $publicModulus, [StringComparison]::Ordinal)) {
        Stop-WithMessage "The JWT private and public keys are not a matching RSA key pair."
    }
}

function Add-SecretDefinition {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][System.Collections.IDictionary]$Values
    )

    foreach ($key in $Values.Keys) {
        if ([string]::IsNullOrWhiteSpace([string]$Values[$key])) {
            Stop-WithMessage "Refusing to create Secret '$Name' with an empty key '$key'."
        }
    }

    $data = [ordered]@{}
    foreach ($key in $Values.Keys) {
        $data[$key] = ConvertTo-Base64Value -Value ([string]$Values[$key])
    }

    $script:ExpectedSecretKeys[$Name] = @($Values.Keys)
    $script:SecretsToApply += [pscustomobject]@{
        Name = $Name
        Data = $data
    }
}

function Get-SecretObject {
    param([Parameter(Mandatory = $true)][string]$Name)

    return (Invoke-KubectlJson -Arguments @(
        "get", "secret", $Name, "-n", $Namespace, "-o", "json", "--ignore-not-found"
    ))
}

function Get-JsonPropertyValue {
    param(
        [Parameter(Mandatory = $false)]$Object,
        [Parameter(Mandatory = $true)][string]$Name
    )

    if ($null -eq $Object) {
        return $null
    }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) {
        return $null
    }
    return $property.Value
}

function Assert-SecretKeysAndValues {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][string[]]$Keys
    )

    $secret = Get-SecretObject -Name $Name
    if ($null -eq $secret) {
        Stop-WithMessage "Required Secret '$Name' is missing from namespace '$Namespace'."
    }

    $secretData = Get-JsonPropertyValue -Object $secret -Name "data"
    foreach ($key in $Keys) {
        $dataProperty = Get-JsonPropertyValue -Object $secretData -Name $key
        if ($null -eq $dataProperty) {
            Stop-WithMessage "Secret '$Name' is missing required key '$key'."
        }
        try {
            $decoded = [Convert]::FromBase64String([string]$dataProperty)
            $text = [Text.Encoding]::UTF8.GetString($decoded)
        }
        catch {
            Stop-WithMessage "Secret '$Name' has invalid data for key '$key'."
        }
        if ([string]::IsNullOrWhiteSpace($text)) {
            Stop-WithMessage "Secret '$Name' contains an empty required value for key '$key'."
        }
    }
}

function Assert-LiveWorkloadSecretReferences {
    $resources = Invoke-KubectlJson -Arguments @(
        "get", "deployments,statefulsets", "-n", $Namespace, "-o", "json", "--ignore-not-found"
    )
    if ($null -eq $resources -or $null -eq $resources.items -or $resources.items.Count -eq 0) {
        Write-Host "No Deployments or StatefulSets are installed yet; live workload reference checks skipped."
        return
    }

    foreach ($resource in $resources.items) {
        $podSpec = $resource.spec.template.spec
        $containers = @()
        $containers += @(Get-JsonPropertyValue -Object $podSpec -Name "containers")
        $containers += @(Get-JsonPropertyValue -Object $podSpec -Name "initContainers")
        foreach ($container in $containers) {
            if ($null -eq $container) { continue }
            foreach ($environmentVariable in @(Get-JsonPropertyValue -Object $container -Name "env")) {
                if ($null -eq $environmentVariable) { continue }
                $valueFrom = Get-JsonPropertyValue -Object $environmentVariable -Name "valueFrom"
                $reference = Get-JsonPropertyValue -Object $valueFrom -Name "secretKeyRef"
                if ($null -eq $reference) { continue }

                $secret = Get-SecretObject -Name $reference.name
                if ($null -eq $secret) {
                    if ((Get-JsonPropertyValue -Object $reference -Name "optional") -eq $true) { continue }
                    Stop-WithMessage "Workload '$($resource.kind)/$($resource.metadata.name)' requires missing Secret '$($reference.name)'."
                }
                $secretData = Get-JsonPropertyValue -Object $secret -Name "data"
                $dataProperty = Get-JsonPropertyValue -Object $secretData -Name $reference.key
                if ($null -eq $dataProperty) {
                    if ((Get-JsonPropertyValue -Object $reference -Name "optional") -eq $true) { continue }
                    Stop-WithMessage "Workload '$($resource.kind)/$($resource.metadata.name)' requires missing key '$($reference.key)' in Secret '$($reference.name)'."
                }

                try {
                    $decodedValue = [Convert]::FromBase64String([string]$dataProperty)
                    $plainValue = [Text.Encoding]::UTF8.GetString($decodedValue)
                }
                catch {
                    Stop-WithMessage "Workload Secret reference '$($reference.name)/$($reference.key)' contains invalid data."
                }
                if ([string]::IsNullOrWhiteSpace($plainValue)) {
                    Stop-WithMessage "Workload Secret reference '$($reference.name)/$($reference.key)' is empty."
                }
            }
        }

        foreach ($imagePullSecret in @(Get-JsonPropertyValue -Object $podSpec -Name "imagePullSecrets")) {
            if ($null -eq $imagePullSecret) { continue }
            if ($null -eq (Get-SecretObject -Name $imagePullSecret.name)) {
                Stop-WithMessage "Workload '$($resource.kind)/$($resource.metadata.name)' references missing image-pull Secret '$($imagePullSecret.name)'."
            }
        }
    }
}

function Assert-AllSecrets {
    foreach ($secretName in $script:ExpectedSecretKeys.Keys) {
        Assert-SecretKeysAndValues -Name $secretName -Keys $script:ExpectedSecretKeys[$secretName]
    }
    Assert-LiveWorkloadSecretReferences
}

function Apply-SecretDefinition {
    param([Parameter(Mandatory = $true)]$Definition)

    $manifest = [ordered]@{
        apiVersion = "v1"
        kind = "Secret"
        metadata = [ordered]@{
            name = $Definition.Name
            namespace = $Namespace
        }
        type = "Opaque"
        data = $Definition.Data
    } | ConvertTo-Json -Depth 8 -Compress

    $applyOutput = $manifest | & kubectl apply -f - 2>&1
    if ($LASTEXITCODE -ne 0) {
        Stop-WithMessage "kubectl failed applying Secret '$($Definition.Name)'. No secret values were printed."
    }
    Write-Host "Applied Secret $($Definition.Name)."
}

try {
    Assert-MinikubeTarget
    Ensure-Namespace

    if ($ValidateOnly) {
        Assert-AllSecrets
        Write-Host "All required Minikube Secrets and live workload Secret references are valid in namespace $Namespace."
        exit 0
    }

    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
    $rabbitmqManifest = Join-Path $repoRoot "k8s\base\rabbitmq\statefulset.yaml"
    $minikubeOverlay = Join-Path $repoRoot "k8s\overlays\minikube\kustomization.yaml"
    if (-not (Test-Path -LiteralPath $rabbitmqManifest) -or -not (Test-Path -LiteralPath $minikubeOverlay)) {
        Stop-WithMessage "Expected Minikube manifests were not found relative to this script."
    }

    $overlayText = Get-Content -LiteralPath $minikubeOverlay -Raw
    if ($overlayText -notmatch "path:\s*/spec/template/spec/imagePullSecrets") {
        Stop-WithMessage "Minikube overlay does not remove imagePullSecrets; inspect the GHCR requirement before running this script."
    }

    $smtpEnabled = $false
    foreach ($configMapPath in @(
        (Join-Path $repoRoot "k8s\base\auth-service\configmap.yaml"),
        (Join-Path $repoRoot "k8s\base\tenant-service\configmap.yaml")
    )) {
        $configText = Get-Content -LiteralPath $configMapPath -Raw
        if ($configText -match 'MAIL_SMTP_AUTH:\s*"?true"?') {
            $smtpEnabled = $true
        }
    }

    if ($smtpEnabled -and $SkipSmtpCredentials) {
        Write-Warning "SMTP authentication is enabled in the checked-in ConfigMaps, but SMTP Secrets will be skipped. Email delivery may fail until SMTP credentials are provided or SMTP authentication is disabled in the ConfigMaps."
    }

    $plannedSecretNames = @(
        "postgres-admin-credentials",
        "auth-service-db-credentials",
        "auth-service-jwt-keys",
        "tenant-service-db-credentials",
        "tenant-internal-service-credentials",
        "tenant-service-rabbitmq-credentials",
        "order-service-credentials",
        "observability-grafana-credentials"
    )
    if (-not $SkipSmtpCredentials) {
        $plannedSecretNames += @("auth-service-mail-credentials", "tenant-service-mail-credentials")
    }

    $existingSecretNames = @()
    foreach ($secretName in $plannedSecretNames) {
        if ($null -ne (Get-SecretObject -Name $secretName)) {
            $existingSecretNames += $secretName
        }
    }
    if ($existingSecretNames.Count -gt 0 -and -not $ReplaceExisting) {
        Stop-WithMessage ("These Secrets already exist: {0}. Run with -ValidateOnly to check them, or review the database/broker state before using -ReplaceExisting." -f ($existingSecretNames -join ", "))
    }
    if ($existingSecretNames.Count -gt 0 -and $ReplaceExisting) {
        Write-Warning "Replacing Kubernetes Secrets does not change passwords stored in initialized PostgreSQL/RabbitMQ volumes."
        $confirmation = Read-Host "Type REPLACE to overwrite the listed Secrets"
        if ($confirmation -cne "REPLACE") {
            Stop-WithMessage "Replacement was not confirmed. No Secret manifests have been applied."
        }
    }

    $postgresVolume = & kubectl get pvc postgres-data-postgres-0 -n $Namespace --ignore-not-found -o name 2>$null
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage "Could not check the PostgreSQL PVC." }
    if (-not [string]::IsNullOrWhiteSpace(($postgresVolume -join ""))) {
        Write-Warning "A PostgreSQL PVC exists. If it has been initialized, every PostgreSQL password you enter must match the existing database roles; changing Secrets alone does not rotate them."
        $dbState = Read-Host "Does this PostgreSQL data volume already contain an initialized database? Enter yes or no"
        if ($dbState -notin @("yes", "no")) { Stop-WithMessage "Enter exactly yes or no." }
        if ($dbState -eq "yes") {
            $dbConfirmation = Read-Host "Type MATCH to confirm you will enter the existing PostgreSQL passwords"
            if ($dbConfirmation -cne "MATCH") { Stop-WithMessage "Existing PostgreSQL credential consistency was not confirmed." }
        }
    }

    $rabbitmqVolume = & kubectl get pvc rabbitmq-data-rabbitmq-0 -n $Namespace --ignore-not-found -o name 2>$null
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage "Could not check the RabbitMQ PVC." }
    if (-not [string]::IsNullOrWhiteSpace(($rabbitmqVolume -join ""))) {
        Write-Warning "A RabbitMQ PVC exists. If it has been initialized, RABBITMQ_DEFAULT_USER/PASS will not rotate the persisted broker user; enter the existing RabbitMQ credentials."
        $rabbitState = Read-Host "Does this RabbitMQ data volume already contain initialized broker data? Enter yes or no"
        if ($rabbitState -notin @("yes", "no")) { Stop-WithMessage "Enter exactly yes or no." }
        if ($rabbitState -eq "yes") {
            $rabbitConfirmation = Read-Host "Type MATCH to confirm you will enter the existing RabbitMQ credentials"
            if ($rabbitConfirmation -cne "MATCH") { Stop-WithMessage "Existing RabbitMQ credential consistency was not confirmed." }
        }
    }

    Write-Host "Collecting required credentials. Values are not written to repository files or displayed."

    $postgresAdminPassword = Read-RequiredSecret "PostgreSQL administrator password for the postgres role"
    $authDbUsername = Read-RequiredText "Auth PostgreSQL role name" "auth_service_app"
    if ($authDbUsername -notmatch '^[A-Za-z_][A-Za-z0-9_]*$') {
        Stop-WithMessage "Auth PostgreSQL role name must contain only letters, digits, and underscores, and must not start with a digit."
    }
    $authDbPassword = Read-RequiredSecret "Auth PostgreSQL role password"

    $tenantDbPassword = Read-RequiredSecret "Tenant PostgreSQL role tenant_service password"
    $tenantMigrationPassword = Read-RequiredSecret "Tenant migration role tenant_service_migrator password"
    $orderDbPassword = Read-RequiredSecret "Order PostgreSQL role order_service password"
    $orderMigrationPassword = Read-RequiredSecret "Order migration role order_service_migrator password"

    $jwtPrivateKey = Read-RequiredSecret "Existing AUTH_JWT_PRIVATE_KEY_BASE64 (PKCS#8 DER; do not generate a replacement here)"
    $jwtPublicKey = Read-RequiredSecret "Existing AUTH_JWT_PUBLIC_KEY_BASE64 (X.509 SubjectPublicKeyInfo DER)"
    Write-Host "Validating JWT key formats and matching RSA modulus..."
    Assert-RsaKeyPair -PrivateKeyBase64 $jwtPrivateKey -PublicKeyBase64 $jwtPublicKey
    Write-Host "JWT key pair validation succeeded."

    $tenantServiceToken = Read-RequiredSecret "Shared TENANT_INTERNAL_SERVICE_TOKEN used by Tenant and Order"
    $orderInternalSecret = Read-RequiredSecret "ORDER_INTERNAL_SECRET used by callers of Order's internal provisioning API"
    $rabbitmqUsername = Read-RequiredText "RabbitMQ username shared by RabbitMQ, Tenant, and Order" "tenantguard"
    $rabbitmqPassword = Read-RequiredSecret "RabbitMQ password shared by RabbitMQ, Tenant, and Order"
    $grafanaPassword = Read-RequiredSecret "Grafana administrator password"

    $smtpUsername = $null
    $smtpPassword = $null
    if (-not $SkipSmtpCredentials) {
        $smtpUsername = Read-Host "SMTP username (used by Auth and Tenant Service)"
        if ([string]::IsNullOrWhiteSpace($smtpUsername)) {
            Stop-WithMessage "SMTP username cannot be empty when creating SMTP Secrets."
        }
        $smtpPassword = Read-RequiredSecret "SMTP password or provider app-password (used by Auth and Tenant Service)"
    }

    Add-SecretDefinition -Name "postgres-admin-credentials" -Values @{
        POSTGRES_PASSWORD = $postgresAdminPassword
    }
    Add-SecretDefinition -Name "auth-service-db-credentials" -Values @{
        DB_USERNAME = $authDbUsername
        DB_PASSWORD = $authDbPassword
    }
    Add-SecretDefinition -Name "auth-service-jwt-keys" -Values @{
        AUTH_JWT_PRIVATE_KEY_BASE64 = $jwtPrivateKey
        AUTH_JWT_PUBLIC_KEY_BASE64 = $jwtPublicKey
    }
    Add-SecretDefinition -Name "tenant-service-db-credentials" -Values @{
        TENANT_DB_USERNAME = "tenant_service"
        TENANT_DB_PASSWORD = $tenantDbPassword
        TENANT_MIGRATION_USERNAME = "tenant_service_migrator"
        TENANT_MIGRATION_PASSWORD = $tenantMigrationPassword
    }
    Add-SecretDefinition -Name "tenant-internal-service-credentials" -Values @{
        TENANT_INTERNAL_SERVICE_TOKEN = $tenantServiceToken
    }
    Add-SecretDefinition -Name "tenant-service-rabbitmq-credentials" -Values @{
        RABBITMQ_USERNAME = $rabbitmqUsername
        RABBITMQ_PASSWORD = $rabbitmqPassword
    }
    Add-SecretDefinition -Name "order-service-credentials" -Values @{
        ORDER_DB_USERNAME = "order_service"
        ORDER_DB_PASSWORD = $orderDbPassword
        ORDER_MIGRATION_USERNAME = "order_service_migrator"
        ORDER_MIGRATION_PASSWORD = $orderMigrationPassword
        ORDER_INTERNAL_SECRET = $orderInternalSecret
        RABBITMQ_USERNAME = $rabbitmqUsername
        RABBITMQ_PASSWORD = $rabbitmqPassword
    }
    Add-SecretDefinition -Name "observability-grafana-credentials" -Values @{
        "admin-password" = $grafanaPassword
    }

    if (-not $SkipSmtpCredentials) {
        Add-SecretDefinition -Name "auth-service-mail-credentials" -Values @{
            MAIL_USERNAME = $smtpUsername
            MAIL_PASSWORD = $smtpPassword
        }
        Add-SecretDefinition -Name "tenant-service-mail-credentials" -Values @{
            MAIL_USERNAME = $smtpUsername
            MAIL_PASSWORD = $smtpPassword
        }
    }

    foreach ($definition in $script:SecretsToApply) {
        Apply-SecretDefinition -Definition $definition
    }

    Assert-AllSecrets
    Write-Host "Secret creation and validation completed for namespace $Namespace."
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
