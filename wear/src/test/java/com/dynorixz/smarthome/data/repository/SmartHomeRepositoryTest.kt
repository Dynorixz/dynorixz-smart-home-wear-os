package com.dynorixz.smarthome.data.repository

import com.dynorixz.smarthome.data.local.SmartHomeCacheDao
import com.dynorixz.smarthome.data.local.SmartHomeCacheEntity
import com.dynorixz.smarthome.data.local.SessionInvalidator
import com.dynorixz.smarthome.data.mapper.SmartHomeMapper
import com.dynorixz.smarthome.data.network.ApiErrorMapper
import com.dynorixz.smarthome.data.network.YandexSmartHomeApi
import com.dynorixz.smarthome.domain.CapabilityAction
import com.dynorixz.smarthome.domain.AppError
import com.dynorixz.smarthome.domain.AppException
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import com.dynorixz.smarthome.domain.DeviceProperty
import com.dynorixz.smarthome.domain.TelevisionControls
import com.dynorixz.smarthome.domain.tvStep
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class SmartHomeRepositoryTest {
    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @Before fun start() { server = MockWebServer(); server.start() }
    @After fun stop() { server.shutdown() }

    @Test
    fun `loads real response and posts documented device action body`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/v1.0/user/info" -> ok(USER_INFO)
                request.path == "/v1.0/devices/d1" -> ok(DEVICE_INFO)
                request.path == "/v1.0/devices/actions" -> ok(ACTION_RESULT)
                else -> MockResponse().setResponseCode(404)
            }
        }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(YandexSmartHomeApi::class.java)
        val dao = FakeDao()
        val repository = SmartHomeRepositoryImpl(
            api, dao, SmartHomeMapper(), json, ApiErrorMapper(json), object : SessionInvalidator {
                override suspend fun invalidate() = Unit
            },
        )

        assertEquals("Лампа", repository.refreshHome().devices.single().name)
        val outcome = repository.executeDeviceAction(
            "d1",
            CapabilityAction("devices.capabilities.on_off", "on", JsonPrimitive(true)),
        )
        assertTrue(outcome.successful)

        val requests = generateSequence { server.takeRequest() }.take(3).toList()
        val action = requests.first { it.path == "/v1.0/devices/actions" }
        val body = action.body.readUtf8()
        assertTrue(body.contains("\"id\":\"d1\""))
        assertTrue(body.contains("\"instance\":\"on\""))
        assertTrue(body.contains("\"value\":true"))
        assertFalse(body.contains("\"relative\""))
    }

    @Test
    fun `TV keeps write-only controls after a query and sends a relative volume step`() = runTest {
        server.enqueue(ok(TV_HOME))
        server.enqueue(ok(TV_DETAIL))
        server.enqueue(ok("""{"status":"ok","devices":[{"id":"tv","capabilities":[{"type":"devices.capabilities.range","state":{"instance":"volume","action_result":{"status":"DONE"}}}]}]}"""))
        server.enqueue(ok(TV_DETAIL))
        val repository = repository(FakeDao())
        repository.refreshHome()
        val device = repository.refreshDevice("tv")
        val controls = TelevisionControls(device)
        assertEquals(true, controls.poweredOn)
        assertEquals(false, controls.volume?.randomAccess)
        assertNull(controls.volume?.value)
        assertEquals(listOf("one", "two"), controls.inputs?.modes)
        val action = checkNotNull(controls.volume?.tvStep(increase = false))
        assertTrue(repository.executeDeviceAction(device.id, action).successful)
        assertEquals("/v1.0/user/info", server.takeRequest().path)
        assertEquals("/v1.0/devices/tv", server.takeRequest().path)
        val request = server.takeRequest()
        assertEquals("/v1.0/devices/actions", request.path)
        assertTrue(request.body.readUtf8().contains(""""instance":"volume","value":-1.0,"relative":true"""))
        assertEquals("/v1.0/devices/tv", server.takeRequest().path)
        assertEquals(listOf("one", "two"), TelevisionControls(repository.observeHome().first()!!.devices.single()).inputs?.modes)
    }

    @Test
    fun `scenario uses documented endpoint`() = runTest {
        server.enqueue(ok("""{"status":"ok","request_id":"scenario-1"}"""))
        val repository = repository(FakeDao())

        val result = repository.executeScenario("good-night")

        assertTrue(result.successful)
        assertEquals("scenario-1", result.requestId)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1.0/scenarios/good-night/actions", request.path)
    }

    @Test
    fun `unauthorized response invalidates session and cache`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"status":"error","request_id":"auth-1"}"""),
        )
        val dao = FakeDao().apply {
            put(SmartHomeCacheEntity(json = USER_INFO, updatedAtMillis = 1L))
        }
        var invalidated = false
        val repository = repository(dao) { invalidated = true }

        val failure = assertFailsWith<AppException> { repository.refreshHome() }

        assertTrue(failure.error is AppError.Unauthorized)
        assertTrue(invalidated)
        assertEquals(null, dao.get())
    }

    @Test
    fun `device offline action becomes typed error`() = runTest {
        server.enqueue(ok(OFFLINE_ACTION_RESULT))
        val repository = repository(FakeDao())

        val failure = assertFailsWith<AppException> {
            repository.executeDeviceAction(
                "d1",
                CapabilityAction("devices.capabilities.on_off", "on", JsonPrimitive(true)),
            )
        }

        assertTrue(failure.error is AppError.DeviceOffline)
    }

    @Test fun `sensor detail accepts nullable provider metadata and preserves its units`() = runTest {
        server.enqueue(ok(SENSOR_HOME))
        server.enqueue(ok("""{"status":"ok","request_id":"nullable","id":"s1","name":null,"type":null,"household_id":null,"groups":null,"capabilities":null,"state":"online","properties":[{"type":"devices.properties.float","parameters":null,"retrievable":null,"reportable":null,"last_updated":"2026-10-20T12:00:00Z","state":{"instance":"temperature","value":25.1}}]}"""))
        val dao = FakeDao()
        val repository = repository(dao)
        repository.refreshHome()
        val device = repository.refreshDevice("s1")
        assertEquals("Климат", device.name)
        val reading = assertIs<DeviceProperty.FloatValue>(device.properties.single())
        assertEquals(25.1, reading.value)
        assertEquals("unit.temperature.celsius", reading.unit)
        assertTrue(device.reachable)
        assertEquals(25.1, repository.observeHome().first()?.devices?.single()?.properties?.filterIsInstance<DeviceProperty.FloatValue>()?.single()?.value)
    }

    @Test fun `offline detail keeps last readings when provider omits property arrays`() = runTest {
        server.enqueue(ok(SENSOR_HOME))
        server.enqueue(ok("""{"status":"ok","id":"s1","state":"offline","properties":null,"capabilities":null}"""))
        val repository = repository(FakeDao())
        repository.refreshHome()
        val device = repository.refreshDevice("s1")
        assertFalse(device.reachable)
        assertEquals(25.0, assertIs<DeviceProperty.FloatValue>(device.properties.single()).value)
    }

    @Test fun `wrong device id cannot overwrite a cached sensor`() = runTest {
        server.enqueue(ok(SENSOR_HOME))
        server.enqueue(ok("""{"status":"ok","id":"someone-else","properties":[]}"""))
        val dao = FakeDao()
        val repository = repository(dao)
        repository.refreshHome()
        val original = dao.get()
        assertIs<AppError.InvalidResponse>(assertFailsWith<AppException> { repository.refreshDevice("s1") }.error)
        assertEquals(original, dao.get())
    }

    @Test fun `one malformed property value does not discard a valid temperature`() = runTest {
        server.enqueue(ok(SENSOR_HOME))
        server.enqueue(ok("""{"status":"ok","id":"s1","properties":[{"type":"devices.properties.float","state":{"instance":"temperature","value":25.1}},{"type":"devices.properties.float","parameters":{"instance":"humidity","unit":"unit.percent"},"state":{"instance":"humidity","value":{"unexpected":true}}}]}"""))
        val repository = repository(FakeDao())
        repository.refreshHome()
        val properties = repository.refreshDevice("s1").properties.filterIsInstance<DeviceProperty.FloatValue>()
        assertEquals(25.1, properties.first().value)
        assertNull(properties.last().value)
    }

    @Test fun `error response still fails and keeps the previous readings`() = runTest {
        server.enqueue(ok(SENSOR_HOME))
        server.enqueue(ok("""{"status":"error","id":"s1","request_id":"bad-reply"}"""))
        val dao = FakeDao()
        val repository = repository(dao)
        repository.refreshHome()
        val original = dao.get()
        assertIs<AppError.InvalidResponse>(assertFailsWith<AppException> { repository.refreshDevice("s1") }.error)
        assertEquals(original, dao.get())
    }

    private fun repository(
        dao: FakeDao,
        invalidate: suspend () -> Unit = {},
    ): SmartHomeRepositoryImpl {
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(YandexSmartHomeApi::class.java)
        return SmartHomeRepositoryImpl(
            api, dao, SmartHomeMapper(), json, ApiErrorMapper(json), object : SessionInvalidator {
                override suspend fun invalidate() = invalidate()
            },
        )
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private class FakeDao : SmartHomeCacheDao {
        private val state = MutableStateFlow<SmartHomeCacheEntity?>(null)
        override fun observe(): Flow<SmartHomeCacheEntity?> = state
        override suspend fun get(): SmartHomeCacheEntity? = state.value
        override suspend fun put(entity: SmartHomeCacheEntity) { state.value = entity }
        override suspend fun clear() { state.value = null }
    }

    private companion object {
        const val SENSOR_HOME = """{"status":"ok","devices":[{"id":"s1","name":"Климат","type":"devices.types.sensor.climate","capabilities":[],"properties":[{"type":"devices.properties.float","retrievable":true,"parameters":{"instance":"temperature","unit":"unit.temperature.celsius"},"state":{"instance":"temperature","value":25.0}}]}]}"""
        const val TV_HOME = """{"status":"ok","devices":[{"id":"tv","name":"Телевизор","type":"devices.types.media_device.tv","capabilities":[{"type":"devices.capabilities.on_off"},{"type":"devices.capabilities.range","parameters":{"instance":"volume","random_access":false}},{"type":"devices.capabilities.mode","parameters":{"instance":"input_source","modes":[{"value":"one"},{"value":"two"}]}}]}]}"""
        const val TV_DETAIL = """{"status":"ok","id":"tv","capabilities":[{"type":"devices.capabilities.on_off","state":{"instance":"on","value":true}}]}"""
        const val USER_INFO = """{"status":"ok","request_id":"r1","rooms":[],"groups":[],"scenarios":[],"households":[],"devices":[{"id":"d1","name":"Лампа","type":"devices.types.light","capabilities":[{"type":"devices.capabilities.on_off","retrievable":true,"state":{"instance":"on","value":false}}],"properties":[]}]}"""
        const val DEVICE_INFO = """{"status":"ok","request_id":"r3","id":"d1","name":"Лампа","type":"devices.types.light","capabilities":[{"type":"devices.capabilities.on_off","retrievable":true,"state":{"instance":"on","value":true}}],"properties":[]}"""
        const val ACTION_RESULT = """{"status":"ok","request_id":"r2","devices":[{"id":"d1","capabilities":[{"type":"devices.capabilities.on_off","state":{"instance":"on","action_result":{"status":"DONE"}}}]}]}"""
        const val OFFLINE_ACTION_RESULT = """{"status":"ok","request_id":"r4","devices":[{"id":"d1","capabilities":[{"type":"devices.capabilities.on_off","state":{"instance":"on","action_result":{"status":"ERROR","error_code":"DEVICE_UNREACHABLE","error_message":"offline"}}}]}]}"""
    }
}
