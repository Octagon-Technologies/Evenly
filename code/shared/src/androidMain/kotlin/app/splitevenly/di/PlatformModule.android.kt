package app.splitevenly.di

import app.splitevenly.data.db.evenlyDatabaseBuilder
import app.splitevenly.data.db.getRoomDatabase
import app.splitevenly.data.remote.installEvenlyDefaults
import app.splitevenly.platform.AiReceiptConsent
import app.splitevenly.platform.AnalyticsConsent
import app.splitevenly.platform.AppleSignIn
import app.splitevenly.platform.CameraPermission
import app.splitevenly.platform.CodeClipboard
import app.splitevenly.platform.ConnectivityObserver
import app.splitevenly.platform.CurrentActivity
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.FilePicker
import app.splitevenly.platform.ImageProcessor
import app.splitevenly.platform.NotificationPermission
import app.splitevenly.platform.PlatformShare
import app.splitevenly.platform.PostHogAnalytics
import app.splitevenly.platform.PushService
import app.splitevenly.platform.ReceiptFileStore
import app.splitevenly.platform.ReceiptUploadScheduler
import app.splitevenly.platform.SecureStorage
import app.splitevenly.platform.UrlOpener
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

actual fun platformModule(): Module =
    module {
        single { getRoomDatabase(evenlyDatabaseBuilder(androidContext())) }
        single { HttpClient(OkHttp) { installEvenlyDefaults() } }

        // Platform abstractions (06 §5). Android actuals need a Context / the foreground Activity.
        single { PostHogAnalytics() }
        single<EvAnalytics> { get<PostHogAnalytics>() }
        single { AnalyticsConsent(get<EvAnalytics>()) }
        single { SecureStorage(androidContext()) }
        single { AiReceiptConsent(get<SecureStorage>()) }
        single { ConnectivityObserver(androidContext()) }
        single { UrlOpener(androidContext()) }
        single { CodeClipboard(androidContext()) }
        single { PlatformShare(androidContext()) }
        single { PushService() }
        single { FilePicker { CurrentActivity.get() } }
        single { AppleSignIn() }
        single { NotificationPermission { CurrentActivity.get() } }
        single { CameraPermission() }
        single { ImageProcessor() }
        single { ReceiptFileStore(androidContext()) }
        single { ReceiptUploadScheduler(androidContext()) }
    }
