[CmdletBinding()]
param(
    [switch]$KeepContainers,
    [switch]$FrontendBrowser
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$compose = Join-Path $repository 'compose.ms04-e2e.yaml'
$project = 'alergoassist-ms04-e2e'
$secretDirectory = Join-Path ([IO.Path]::GetTempPath()) "alergoassist-ms04-e2e-$([guid]::NewGuid())"
$clientDirectory = Join-Path $secretDirectory 'client'
$composeArgs = @('-p', $project, '-f', $compose)
$random = [Random]::new()

function New-Secret {
    param([int]$Length = 32)
    $alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789-_!'
    -join (1..$Length | ForEach-Object { $alphabet[$random.Next(0, $alphabet.Length)] })
}

function Invoke-Compose {
    param([string[]]$Arguments)
    & docker compose @composeArgs @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Docker Compose failed: $($Arguments -join ' ')" }
}

function Invoke-E2eRest {
    param(
        [string]$Method,
        [string]$Uri,
        [string]$Token,
        [object]$Body,
        [string]$IdempotencyKey
    )
    $headers = @{ 'X-Correlation-ID' = ([guid]::NewGuid().ToString()) }
    if ($Uri.StartsWith('http://127.0.0.1:18081/')) { $headers['X-Identity-Client'] = 'native' }
    if ($Token) { $headers.Authorization = "Bearer $Token" }
    if ($IdempotencyKey) { $headers['Idempotency-Key'] = $IdempotencyKey }
    $params = @{ Method = $Method; Uri = $Uri; Headers = $headers; ErrorAction = 'Stop' }
    if ($null -ne $Body) {
        $params.ContentType = 'application/json'
        $params.Body = ($Body | ConvertTo-Json -Depth 8 -Compress)
    }
    try {
        Invoke-RestMethod @params
    } catch {
        $response = $_.Exception.Response
        if ($response) {
            $reader = [IO.StreamReader]::new($response.GetResponseStream())
            try { $detail = $reader.ReadToEnd() } finally { $reader.Dispose() }
            throw "REST $Method $Uri failed with HTTP $([int]$response.StatusCode): $detail"
        }
        throw
    }
}

function Wait-Healthy {
    for ($i = 0; $i -lt 36; $i++) {
        $rows = @(docker compose @composeArgs ps --format json | ConvertFrom-Json)
        if ($rows.Count -eq 11 -and @($rows | Where-Object { $_.Health -and $_.Health -ne 'healthy' }).Count -eq 0) { return }
        Start-Sleep -Seconds 5
    }
    docker compose @composeArgs ps
    throw 'The isolated E2E stack did not become healthy.'
}

function Wait-RabbitHealthy {
    for ($i = 0; $i -lt 36; $i++) {
        $rows = @(docker compose @composeArgs ps appointment-rabbitmq --format json | ConvertFrom-Json)
        if ($rows.Count -eq 1 -and $rows[0].Health -eq 'healthy') { return }
        Start-Sleep -Seconds 5
    }
    docker compose @composeArgs ps appointment-rabbitmq
    throw 'RabbitMQ did not become healthy before the remaining E2E services started.'
}

function New-E2eKeys {
    $source = Join-Path $clientDirectory 'E2eKeyGenerator.java'
    $javaSource = @'
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;

public final class E2eKeyGenerator {
    private static String pem(String label, byte[] value) {
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(value)
                + "\n-----END " + label + "-----\n";
    }
    public static void main(String[] args) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        Files.writeString(Path.of(args[0]), pem("PRIVATE KEY", pair.getPrivate().getEncoded()));
        Files.writeString(Path.of(args[1]), pem("PUBLIC KEY", pair.getPublic().getEncoded()));
    }
}
'@
    [IO.File]::WriteAllText($source, $javaSource, [Text.UTF8Encoding]::new($false))
    & javac -d $clientDirectory $source
    if ($LASTEXITCODE -ne 0) { throw 'The JDK could not compile the temporary key generator.' }
    & java -cp $clientDirectory E2eKeyGenerator (Join-Path $secretDirectory 'jwt-private.pem') (Join-Path $secretDirectory 'jwt-public.pem')
    if ($LASTEXITCODE -ne 0) { throw 'The JDK could not generate temporary RSA keys.' }
}

function Invoke-GrpcClient {
    param([string]$AccessToken, [string]$AppointmentId)
    $source = Join-Path $clientDirectory 'Ms04E2eGrpcClient.java'
    $classpathFile = Join-Path $clientDirectory 'classpath.txt'
    $javaSource = @'
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.ClinicalFields;
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.CompleteRequest;
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.ConsultationApiGrpc;
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.CreateDraftRequest;
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.GetRequest;
import com.alergoassist.consultation.infrastructure.adapter.in.grpc.UpdateDraftRequest;
import io.grpc.ClientInterceptors;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class Ms04E2eGrpcClient {
    private static ConsultationApiGrpc.ConsultationApiBlockingStub authorized(ManagedChannel channel) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                "Bearer " + System.getenv("MS04_E2E_ACCESS_TOKEN"));
        headers.put(Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER), UUID.randomUUID().toString());
        return ConsultationApiGrpc.newBlockingStub(ClientInterceptors.intercept(channel,
                MetadataUtils.newAttachHeadersInterceptor(headers))).withDeadlineAfter(10, TimeUnit.SECONDS);
    }

    private static void print(String operation, String id, String status, long version) {
        System.out.println(operation + " id=" + id + " status=" + status + " version=" + version);
    }

    public static void main(String[] args) {
        ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", 19094).usePlaintext().build();
        try {
            var stub = authorized(channel);
            var fields = ClinicalFields.newBuilder().setReason("Synthetic E2E consultation")
                    .setSymptoms("Synthetic symptoms").setObservations("Synthetic observations").build();
            var created = stub.createDraft(CreateDraftRequest.newBuilder().setAppointmentId(args[0]).setFields(fields).build());
            print("CREATE", created.getId(), created.getStatus(), created.getVersion());
            var loaded = stub.get(GetRequest.newBuilder().setConsultationId(created.getId()).build());
            print("GET", loaded.getId(), loaded.getStatus(), loaded.getVersion());
            var updatedFields = fields.toBuilder().setObservations("Synthetic updated observations").build();
            var updated = stub.updateDraft(UpdateDraftRequest.newBuilder().setConsultationId(created.getId())
                    .setVersion(loaded.getVersion()).setFields(updatedFields).build());
            print("UPDATE", updated.getId(), updated.getStatus(), updated.getVersion());
            var completed = stub.complete(CompleteRequest.newBuilder().setConsultationId(created.getId())
                    .setVersion(updated.getVersion()).setFields(updatedFields).build());
            print("COMPLETE", completed.getId(), completed.getStatus(), completed.getVersion());
            try {
                stub.updateDraft(UpdateDraftRequest.newBuilder().setConsultationId(created.getId())
                        .setVersion(completed.getVersion()).setFields(updatedFields).build());
                throw new IllegalStateException("A completed consultation accepted an update.");
            } catch (StatusRuntimeException expected) {
                System.out.println("FINAL_UPDATE_REJECTED code=" + expected.getStatus().getCode());
            }
        } finally {
            channel.shutdownNow();
        }
    }
}

'@
    [IO.File]::WriteAllText($source, $javaSource, [Text.UTF8Encoding]::new($false))
    & mvn -q -f (Join-Path $repository 'backend/services/consultation-service/pom.xml') dependency:build-classpath "-Dmdep.outputFile=$classpathFile"
    if ($LASTEXITCODE -ne 0) { throw 'Could not resolve the existing gRPC client classpath.' }
    $cp = (Get-Content $classpathFile -Raw).Trim()
    $fullCp = "$(Join-Path $repository 'backend/services/consultation-service/target/classes');$cp"
    & javac -cp $fullCp -d $clientDirectory $source
    if ($LASTEXITCODE -ne 0) { throw 'Could not compile the temporary gRPC client.' }
    $oldToken = $env:MS04_E2E_ACCESS_TOKEN
    $env:MS04_E2E_ACCESS_TOKEN = $AccessToken
    try {
        & java -cp "$clientDirectory;$fullCp" Ms04E2eGrpcClient $AppointmentId
        if ($LASTEXITCODE -ne 0) { throw 'The external gRPC client failed.' }
    } finally {
        if ($null -eq $oldToken) { Remove-Item Env:MS04_E2E_ACCESS_TOKEN -ErrorAction SilentlyContinue }
        else { $env:MS04_E2E_ACCESS_TOKEN = $oldToken }
    }
}

function Invoke-FrontendBrowser {
    param([string]$AppointmentId, [string]$DoctorPassword, [string]$AssistantPassword)
    $source = Join-Path $clientDirectory 'ms04-frontend-e2e.cjs'
    $code = @'
const path = require('path');
const { chromium } = require(require.resolve('@playwright/test', { paths: [path.join(process.cwd(), 'frontend')] }));
const appointmentId = process.env.MS04_E2E_APPOINTMENT_ID;
const doctorPassword = process.env.MS04_E2E_DOCTOR_PASSWORD;
const assistantPassword = process.env.MS04_E2E_ASSISTANT_PASSWORD;
(async () => {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage();
  const signIn = async (username, password) => {
    await page.goto('http://127.0.0.1:5173/iniciar-sesion');
    await page.getByLabel('Nombre de usuario').fill(username);
    await page.getByRole('textbox', { name: 'Contraseña' }).fill(password);
    await page.getByRole('button', { name: 'Iniciar sesión' }).click();
    await page.waitForURL('http://127.0.0.1:5173/');
  };
  await signIn('e2e-doctor', doctorPassword);
  await page.goto(`http://127.0.0.1:5173/citas/${appointmentId}/consulta`);
  await page.getByRole('button', { name: 'Iniciar consulta' }).click();
  await page.locator('textarea').nth(0).fill('Browser synthetic reason');
  await page.locator('textarea').nth(1).fill('Browser synthetic symptoms');
  await page.getByRole('button', { name: 'Guardar borrador' }).click();
  await page.waitForTimeout(400);
  await page.reload();
  await page.locator('textarea').nth(0).waitFor({ state: 'visible' });
  if ((await page.locator('textarea').nth(0).inputValue()) !== 'Browser synthetic reason') throw new Error('Draft was not recovered');
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Finalizar consulta' }).click();
  await page.getByText('Consulta finalizada. Solo lectura.').waitFor();
  if (await page.locator('textarea').count() !== 0 || (await page.getByText('Consulta finalizada. Solo lectura.').count()) !== 1) throw new Error('Completed consultation is not read-only');
  await page.getByRole('button', { name: 'Cerrar sesión' }).click();
  await page.waitForURL('http://127.0.0.1:5173/iniciar-sesion');
  await signIn('e2e-assistant', assistantPassword);
  await page.goto(`http://127.0.0.1:5173/citas/${appointmentId}/consulta`);
  if ((await page.locator('textarea').count()) !== 0 || (await page.getByRole('alert').count()) === 0) throw new Error('Assistant was not denied clinical access');
  console.log('FRONTEND_E2E PASS draft-recovered completed-readonly assistant-denied');
  await browser.close();
})().catch(async error => { console.error(error.message); process.exitCode = 1; });
'@
    [IO.File]::WriteAllText($source, $code, [Text.UTF8Encoding]::new($false))
    $oldPort = $env:CONSULTATION_GRPC_WEB_PORT
    $oldAppointment = $env:APPOINTMENT_DEV_PORT
    $oldPatient = $env:PATIENT_DEV_PORT
    $oldIdentity = $env:IDENTITY_DEV_PORT
    $oldPassword = $env:MS04_E2E_DOCTOR_PASSWORD
    $oldAssistantPassword = $env:MS04_E2E_ASSISTANT_PASSWORD
    $oldAppointmentId = $env:MS04_E2E_APPOINTMENT_ID
    $env:CONSULTATION_GRPC_WEB_PORT = '19085'; $env:APPOINTMENT_DEV_PORT = '18083'; $env:PATIENT_DEV_PORT = '18082'; $env:IDENTITY_DEV_PORT = '18081'
    $env:MS04_E2E_DOCTOR_PASSWORD = $DoctorPassword; $env:MS04_E2E_ASSISTANT_PASSWORD = $AssistantPassword; $env:MS04_E2E_APPOINTMENT_ID = $AppointmentId
    $vite = Start-Process npm.cmd -ArgumentList 'run','dev','--','--host','127.0.0.1','--port','5173' -WorkingDirectory (Join-Path $repository 'frontend') -PassThru -WindowStyle Hidden
    try {
        for ($i = 0; $i -lt 30; $i++) { try { Invoke-WebRequest http://127.0.0.1:5173/iniciar-sesion -UseBasicParsing -TimeoutSec 2 | Out-Null; break } catch { Start-Sleep -Seconds 1 } }
        & node $source
        if ($LASTEXITCODE -ne 0) { throw 'The browser E2E flow failed.' }
    } finally {
        Stop-Process -Id $vite.Id -Force -ErrorAction SilentlyContinue
        if ($null -eq $oldPort) { Remove-Item Env:CONSULTATION_GRPC_WEB_PORT -ErrorAction SilentlyContinue } else { $env:CONSULTATION_GRPC_WEB_PORT = $oldPort }
        if ($null -eq $oldAppointment) { Remove-Item Env:APPOINTMENT_DEV_PORT -ErrorAction SilentlyContinue } else { $env:APPOINTMENT_DEV_PORT = $oldAppointment }
        if ($null -eq $oldPatient) { Remove-Item Env:PATIENT_DEV_PORT -ErrorAction SilentlyContinue } else { $env:PATIENT_DEV_PORT = $oldPatient }
        if ($null -eq $oldIdentity) { Remove-Item Env:IDENTITY_DEV_PORT -ErrorAction SilentlyContinue } else { $env:IDENTITY_DEV_PORT = $oldIdentity }
        if ($null -eq $oldPassword) { Remove-Item Env:MS04_E2E_DOCTOR_PASSWORD -ErrorAction SilentlyContinue } else { $env:MS04_E2E_DOCTOR_PASSWORD = $oldPassword }
        if ($null -eq $oldAssistantPassword) { Remove-Item Env:MS04_E2E_ASSISTANT_PASSWORD -ErrorAction SilentlyContinue } else { $env:MS04_E2E_ASSISTANT_PASSWORD = $oldAssistantPassword }
        if ($null -eq $oldAppointmentId) { Remove-Item Env:MS04_E2E_APPOINTMENT_ID -ErrorAction SilentlyContinue } else { $env:MS04_E2E_APPOINTMENT_ID = $oldAppointmentId }
    }
}

$composeStarted = $false
try {
    New-Item -ItemType Directory -Force -Path $secretDirectory, $clientDirectory | Out-Null
    $env:MS04_E2E_SECRET_DIR = ($secretDirectory -replace '\\', '/')
    $env:MS04_E2E_VOLUME_PREFIX = "alergoassist-ms04-e2e-$([guid]::NewGuid())"
    $env:MS04_E2E_IDENTITY_DB_PASSWORD = New-Secret
    $env:MS04_E2E_PATIENT_DB_PASSWORD = New-Secret
    $env:MS04_E2E_APPOINTMENT_DB_PASSWORD = New-Secret
    $env:MS04_E2E_CONSULTATION_DB_PASSWORD = New-Secret
    $env:MS04_E2E_RABBIT_PASSWORD = New-Secret
    $adminPassword = New-Secret 24
    [IO.File]::WriteAllText((Join-Path $secretDirectory 'initial-admin-password.txt'), $adminPassword,
        [Text.UTF8Encoding]::new($false))
    New-E2eKeys
    Remove-Item Env:MS04_E2E_IDENTITY_DB_PASSWORD, Env:MS04_E2E_PATIENT_DB_PASSWORD, Env:MS04_E2E_APPOINTMENT_DB_PASSWORD, Env:MS04_E2E_CONSULTATION_DB_PASSWORD, Env:MS04_E2E_RABBIT_PASSWORD -ErrorAction SilentlyContinue
    $env:MS04_E2E_IDENTITY_DB_PASSWORD = New-Secret
    $env:MS04_E2E_PATIENT_DB_PASSWORD = New-Secret
    $env:MS04_E2E_APPOINTMENT_DB_PASSWORD = New-Secret
    $env:MS04_E2E_CONSULTATION_DB_PASSWORD = New-Secret
    $env:MS04_E2E_RABBIT_PASSWORD = New-Secret
    # Keep the same values in Compose for the database and applications.
    $dbPasswords = @{
        identity = $env:MS04_E2E_IDENTITY_DB_PASSWORD; patient = $env:MS04_E2E_PATIENT_DB_PASSWORD;
        appointment = $env:MS04_E2E_APPOINTMENT_DB_PASSWORD; consultation = $env:MS04_E2E_CONSULTATION_DB_PASSWORD;
        rabbit = $env:MS04_E2E_RABBIT_PASSWORD
    }
    # Recreate the password file after all temporary material is ready.
    [IO.File]::WriteAllText((Join-Path $secretDirectory 'initial-admin-password.txt'), $adminPassword,
        [Text.UTF8Encoding]::new($false))
    & docker compose @composeArgs config --quiet
    if ($LASTEXITCODE -ne 0) { throw 'The isolated Compose configuration is invalid.' }
    Invoke-Compose @('up', '-d', '--wait', 'appointment-rabbitmq')
    Wait-RabbitHealthy
    Invoke-Compose @('up', '-d', '--wait')
    $composeStarted = $true
    Wait-Healthy
    Invoke-Compose @('exec', '-T', 'appointment-kafka', '/opt/kafka/bin/kafka-topics.sh', '--bootstrap-server', 'localhost:9092', '--create', '--if-not-exists', '--topic', 'consultation.events.v1', '--partitions', '1', '--replication-factor', '1')
    Write-Output 'STACK healthy'

    $identity = 'http://127.0.0.1:18081'
    $patient = 'http://127.0.0.1:18082'
    $appointment = 'http://127.0.0.1:18083'
    $admin = Invoke-E2eRest POST "$identity/api/v1/auth/login" $null @{username='initial-admin'; password=$adminPassword} $null
    $adminToken = $admin.accessToken
    Write-Output 'ADMIN authenticated'
    $doctorPassword = New-Secret 24
    $doctor = Invoke-E2eRest POST "$identity/api/v1/users" $adminToken @{firstName='E2E';lastName='Doctor';email='e2e-doctor@example.test';username='e2e-doctor';password=$doctorPassword;roles=@('DOCTOR')} $null
    $doctorId = $doctor.id
    $doctorLogin = Invoke-E2eRest POST "$identity/api/v1/auth/login" $null @{username='e2e-doctor';password=$doctorPassword} $null
    $doctorToken = $doctorLogin.accessToken
    $assistantPassword = New-Secret 24
    $assistant = Invoke-E2eRest POST "$identity/api/v1/users" $adminToken @{firstName='E2E';lastName='Assistant';email='e2e-assistant@example.test';username='e2e-assistant';password=$assistantPassword;roles=@('ASSISTANT')} $null
    $assistantLogin = Invoke-E2eRest POST "$identity/api/v1/auth/login" $null @{username='e2e-assistant';password=$assistantPassword} $null
    $assistantToken = $assistantLogin.accessToken
    $patientBody = @{documentType='NATIONAL_ID';documentNumber='1710034065';firstName='Synthetic';lastName='Patient';birthDate='1990-01-01';sex='UNKNOWN';email='e2e-patient@example.test';phone='+593999999999';address='Synthetic'}
    Write-Output 'PATIENT create starting'
    $patientView = Invoke-E2eRest POST "$patient/api/v1/patients" $assistantToken $patientBody $null
    $patientId = $patientView.id
    Write-Output "PATIENT created id=$patientId version=$($patientView.version)"
    Write-Output 'PATIENT assignment starting'
    Invoke-E2eRest PUT "$patient/api/v1/patients/$patientId/assignment" $assistantToken @{doctorId=$doctorId;reason='E2E synthetic assignment';version=$patientView.version} $null | Out-Null
    Write-Output 'PATIENT assignment completed'
    Write-Output "SYNTHETIC doctorId=$doctorId patientId=$patientId"
    $tomorrow = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTimeOffset]::Now, 'SA Pacific Standard Time').Date.AddDays(2)
    $day = $tomorrow.DayOfWeek.ToString().ToUpperInvariant()
    Invoke-E2eRest PUT "$appointment/api/v1/appointments/schedules/$doctorId" $adminToken @{windows=@(@{day=$day;startAt='00:00';endAt='23:59'})} $null | Out-Null
    $start = "$($tomorrow.ToString('yyyy-MM-dd'))`T10:30:00-05:00"
    $booking = Invoke-E2eRest -Method POST -Uri "$appointment/api/v1/appointments" -Token $doctorToken -Body @{patientId=$patientId;startAt=$start} -IdempotencyKey ('e2e-' + [guid]::NewGuid())
    $appointmentId = $booking.id
    $waiting = Invoke-E2eRest PATCH "$appointment/api/v1/appointments/$appointmentId/status" $doctorToken @{status='WAITING';version=$booking.version} $null
    Write-Output "APPOINTMENT initial=$($booking.status) waiting=$($waiting.status) version=$($waiting.version) id=$appointmentId"
    if ($FrontendBrowser) {
        Invoke-FrontendBrowser $appointmentId $doctorPassword $assistantPassword
    } else {
        Invoke-GrpcClient $doctorToken $appointmentId
    }
    $after = Invoke-E2eRest GET "$appointment/api/v1/appointments/$appointmentId" $doctorToken $null $null
    Write-Output "APPOINTMENT final=$($after.status) version=$($after.version)"
    $rows = @(docker compose @composeArgs exec -T consultation-db psql -U consultation_user -d consultation_db -Atc "select id,appointment_id,patient_id,doctor_id,status,version from consultations" )
    $rows | ForEach-Object { Write-Output "CONSULTATION $_" }
    $audit = @(docker compose @composeArgs exec -T consultation-db psql -U consultation_user -d consultation_db -Atc "select action,actor_id,correlation_id from consultation_audit order by occurred_at" )
    $audit | ForEach-Object { Write-Output "AUDIT $_" }
    $outbox = @(docker compose @composeArgs exec -T consultation-db psql -U consultation_user -d consultation_db -Atc "select event_type,published_at,attempts from consultation_outbox" )
    $outbox | ForEach-Object { Write-Output "OUTBOX $_" }
    $eventFound = $false
    for ($i = 0; $i -lt 12 -and -not $eventFound; $i++) {
        $events = @(docker compose @composeArgs exec -T appointment-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic consultation.events.v1 --from-beginning --timeout-ms 5000 --max-messages 1 2>$null)
        if (($events -join "`n") -match 'ConsultationCompleted') { $eventFound = $true; Write-Output 'KAFKA ConsultationCompleted received' }
        if (-not $eventFound) { Start-Sleep -Seconds 1 }
    }
    if (-not $eventFound) { throw 'Kafka consumer did not receive ConsultationCompleted.' }
    Write-Output 'E2E PASS'
} finally {
    if ($composeStarted -and -not $KeepContainers) {
        try { docker compose @composeArgs down --volumes --remove-orphans --timeout 30 | Out-Null } catch { Write-Warning "Could not fully remove the temporary Compose resources: $($_.Exception.Message)" }
    }
    $adminPassword = $null
    $dbPasswords = $null
    Remove-Item Env:MS04_E2E_SECRET_DIR, Env:MS04_E2E_VOLUME_PREFIX, Env:MS04_E2E_IDENTITY_DB_PASSWORD, Env:MS04_E2E_PATIENT_DB_PASSWORD, Env:MS04_E2E_APPOINTMENT_DB_PASSWORD, Env:MS04_E2E_CONSULTATION_DB_PASSWORD, Env:MS04_E2E_RABBIT_PASSWORD -ErrorAction SilentlyContinue
    if (Test-Path $secretDirectory) { Remove-Item -LiteralPath $secretDirectory -Recurse -Force }
}
