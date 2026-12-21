package com.pengtou.badgelite

import android.content.Context
import com.pengtou.badgelite.data.ai.AiImageClient
import com.pengtou.badgelite.data.ai.AiVaultStore
import com.pengtou.badgelite.data.cast.AndroidCastNetworkResolver
import com.pengtou.badgelite.data.cast.CastNetworkResolver
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.data.storage.GalleryCache
import com.pengtou.badgelite.data.storage.LocalWorksRepository
import com.pengtou.badgelite.data.update.AppUpdateClient

class AppContainer(val appContext: Context) {
    val worksRepo = LocalWorksRepository(appContext)
    val imageProcessor = ImageProcessor(appContext)
    val galleryCache = GalleryCache(appContext.filesDir)
    val aiVault = AiVaultStore(appContext)
    val aiClient: AiImageClient by lazy { AiImageClient() }
    val updateClient: AppUpdateClient by lazy { AppUpdateClient() }
    val castNetworkResolver: CastNetworkResolver = AndroidCastNetworkResolver(appContext)
}
