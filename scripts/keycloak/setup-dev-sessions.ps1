# LOCAL DEVELOPMENT ONLY: easier sign-in while building and testing TransitHub.
#
# What it changes in the local "staff" realm:
#   * sessions last a working day: 8 hours without activity, 24 hours at most
#     (production: 30 minutes and 10 hours, ADR-0017);
#   * "Remember me" on the sign-in page, so a restarted browser stays signed in;
#   * brute-force protection ON (as in production): 5 wrong tries lock the account for
#     a few minutes, rising with repeated failures.
# Optionally, -ResetAuthenticatorFor <email> removes one person's authenticator app, so
# they can sign in with just their password (or scan a new QR code if one is required).
#
# Run from the repository root, with Keycloak running:
#   powershell -ExecutionPolicy Bypass -File scripts\keycloak\setup-dev-sessions.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\keycloak\setup-dev-sessions.ps1 -ResetAuthenticatorFor andrew@gmail.com
# Undo with -Production (restores 30 minutes / 10 hours, no "Remember me").

param(
    [string]$KeycloakHome = 'C:\Users\dell\tools\keycloak-26.8.2',
    [string]$Server = 'http://localhost:8180',
    [string]$Realm = 'staff',
    [string]$AdminUser = 'admin',
    [string]$ResetAuthenticatorFor = '',
    [switch]$Production
)

$ErrorActionPreference = 'Stop'
$kcadm = Join-Path $KeycloakHome 'bin\kcadm.bat'
if (-not (Test-Path $kcadm)) { throw "kcadm.bat not found under $KeycloakHome. Pass -KeycloakHome <folder>." }

function Invoke-Kc([string]$Arguments) {
    $out = & cmd /c "`"$kcadm`" $Arguments 2>&1"
    if ($LASTEXITCODE -ne 0) { throw "kcadm $Arguments failed: $($out -join ' ')" }
    return ($out -join "`n")
}

# Sign in to the admin API. The password is asked here and handed to kcadm only for
# this sign-in; it is not stored.
$secure = Read-Host -AsSecureString "Keycloak admin password (user '$AdminUser')"
$plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
& $kcadm config credentials --server $Server --realm master --user $AdminUser --password $plain
$plain = $null
if ($LASTEXITCODE -ne 0) { throw 'Could not sign in to Keycloak as administrator. Check the password in transithub-dev-logins.txt.' }

if ($Production) {
    $idle = 1800; $max = 36000; $remember = 'false'
    Write-Host 'Restoring production session rules: 30 minutes idle, 10 hours maximum, no "Remember me".'
} else {
    $idle = 28800; $max = 86400; $remember = 'true'
    Write-Host 'Development session rules: 8 hours idle, 24 hours maximum, "Remember me" on.'
}
Invoke-Kc ("update realms/$Realm -s ssoSessionIdleTimeout=$idle -s ssoSessionMaxLifespan=$max " +
           "-s rememberMe=$remember -s ssoSessionIdleTimeoutRememberMe=$idle -s ssoSessionMaxLifespanRememberMe=$max") | Out-Null

Write-Host 'Brute-force protection on: 5 failures lock the account, 1 minute at first, up to 15 minutes.'
Invoke-Kc ("update realms/$Realm -s bruteForceProtected=true -s failureFactor=5 -s waitIncrementSeconds=60 " +
           "-s maxFailureWaitSeconds=900 -s maxDeltaTimeSeconds=43200 -s permanentLockout=false") | Out-Null

if ($ResetAuthenticatorFor) {
    $users = Invoke-Kc "get users -r $Realm -q email=$ResetAuthenticatorFor -q exact=true --fields id,email" | ConvertFrom-Json
    if (@($users).Count -eq 0) { throw "No account with the email $ResetAuthenticatorFor." }
    $userId = @($users)[0].id
    $credentials = Invoke-Kc "get users/$userId/credentials -r $Realm" | ConvertFrom-Json
    $otp = @($credentials) | Where-Object { $_.type -eq 'otp' }
    foreach ($c in $otp) {
        Invoke-Kc "delete users/$userId/credentials/$($c.id) -r $Realm" | Out-Null
    }
    Write-Host "Removed $(@($otp).Count) authenticator(s) from $ResetAuthenticatorFor."
}

Write-Host ''
Write-Host 'Done. Sign out and in again for the new session times to apply.'
Write-Host 'For no authenticator step for NEW staff, the backend runs with TRANSITHUB_REQUIRE_AUTHENTICATOR=false (the default in the dev profile).'
