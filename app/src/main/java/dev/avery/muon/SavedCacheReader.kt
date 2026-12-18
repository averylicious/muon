@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource

/** No upstream and no sink: a missing byte fails rather than reaching Tauon or creating cache files. */
internal fun savedCacheReader(cache: Cache, files: DataSource.Factory? = null): DataSource =
    CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)
        .apply { if (files != null) setCacheReadDataSourceFactory(files) }.createDataSource()
