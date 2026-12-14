package com.memfault.bort.uploader

import com.memfault.bort.DeviceInfo
import com.memfault.bort.DeviceInfoProvider
import com.memfault.bort.MarFileUploadPayload
import com.memfault.bort.Payload
import com.memfault.bort.Payload.MarPayload
import com.memfault.bort.SOFTWARE_TYPE
import com.memfault.bort.http.ProjectKeyAuthenticated
import com.memfault.bort.http.gzip
import com.memfault.bort.reporting.Reporting
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Url
import java.io.File
import javax.inject.Inject
import kotlin.time.measureTimedValue

const val SYNC_MEMFAULT_UPLOAD_BYTES_METRIC = "sync_memfault_upload_bytes"
const val SYNC_MEMFAULT_UPLOAD_DURATION_MS_METRIC = "sync_memfault_upload_duration_ms"

// Smaller uploads are dominated by latency, which would skew the bandwidth estimate.
private const val MIN_BANDWIDTH_UPLOAD_BYTES = 1024L * 1024L

enum class PrepareFileKind(val value: String) {
    MAR("mar"),
}

@Serializable
data class PrepareRequestData(
    val device: Device,
    val kind: PrepareFileKind,
    val size: Long,
) {
    @Serializable
    data class Device(
        @SerialName("hardware_version")
        val hardwareVersion: String,
        @SerialName("software_version")
        val softwareVersion: String,
        @SerialName("software_type")
        val softwareType: String,
        @SerialName("device_serial")
        val deviceSerial: String,
    )
}

@Serializable
data class PrepareResponseData(
    val upload_url: String,
    val token: String,
)

@Serializable
data class PrepareResult(
    val data: PrepareResponseData,
)

interface PreparedUploadService {
    @POST("/api/v0/upload")
    @ProjectKeyAuthenticated
    suspend fun prepare(
        @Body args: PrepareRequestData,
    ): Response<PrepareResult>

    @PUT
    suspend fun upload(
        @Url url: String,
        @Body file: RequestBody,
        @Header("Content-Encoding") contentEncoding: String? = null,
    ): Response<Unit>

    @POST("/api/v0/upload/mar")
    @ProjectKeyAuthenticated
    suspend fun commitMar(
        @Body payload: MarFileUploadPayload,
    ): Response<Unit>
}

/**
 * A client to upload files to Memfault's ("prepared") file upload API.
 */
class PreparedUploader @Inject constructor(
    private val preparedUploadService: PreparedUploadService,
    private val deviceInfoProvider: DeviceInfoProvider,
) {
    private val uploadBytesMetric = Reporting.report().counter(name = SYNC_MEMFAULT_UPLOAD_BYTES_METRIC)
    private val uploadDurationMetric = Reporting.report().counter(name = SYNC_MEMFAULT_UPLOAD_DURATION_MS_METRIC)

    /**
     * Prepare a file upload.
     */
    suspend fun prepare(
        file: File,
        kind: PrepareFileKind,
    ): Response<PrepareResult> =
        preparedUploadService.prepare(
            PrepareRequestData(
                device = deviceInfoProvider.getDeviceInfo().asDevice(),
                kind = kind,
                size = file.length(),
            ),
        )

    /**
     * Upload a prepared file from an FileInputStream or ByteArrayInputStream.
     */
    suspend fun upload(
        file: File,
        uploadUrl: String,
        shouldCompress: Boolean = true,
    ): Response<Unit> {
        val body = file.asRequestBody("application/octet-stream".toMediaType()).let {
            if (shouldCompress) it.gzip() else it
        }
        // For gzip, contentLength() runs a separate compression pass to count bytes, so call it before timing.
        val bytes = body.contentLength()
        val (response, duration) = measureTimedValue {
            preparedUploadService.upload(
                url = uploadUrl,
                file = body,
                contentEncoding = if (shouldCompress) "gzip" else null,
            )
        }
        if (response.isSuccessful && bytes >= MIN_BANDWIDTH_UPLOAD_BYTES) {
            uploadBytesMetric.incrementBy(bytes)
            uploadDurationMetric.incrementBy(duration.inWholeMilliseconds)
        }
        return response
    }

    /**
     * Commit an uploaded bug report.
     */
    suspend fun commit(token: String, wrapper: Payload): Response<Unit> = when (wrapper) {
        is MarPayload -> {
            preparedUploadService.commitMar(wrapper.payload.copy(file = wrapper.payload.file.copy(token = token)))
        }
    }
}

fun DeviceInfo.asDevice() = PrepareRequestData.Device(
    hardwareVersion = hardwareVersion,
    deviceSerial = deviceSerial,
    softwareVersion = softwareVersion,
    softwareType = SOFTWARE_TYPE,
)

fun Payload.kind() = when (this) {
    is MarPayload -> PrepareFileKind.MAR
}
