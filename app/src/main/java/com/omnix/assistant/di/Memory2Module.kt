package com.omnix.assistant.di

import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.memory.manager.Memory2Access
import com.omnix.assistant.agent.memory.v2.store.EmbeddingSearchProvider
import com.omnix.assistant.agent.memory.v2.store.LocalFactExtractorProvider
import com.omnix.assistant.agent.memory.v2.store.LocalLlmFactExtractor
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.agent.memory.v2.store.MemoryV2Dao
import com.omnix.assistant.data.local.OmnixDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** OMNIX Memory 2.0: Room-таблицы v8, извлечение уровня 3, доступ для OmniMemoryManager. */
@Module
@InstallIn(SingletonComponent::class)
object Memory2Module {

    @Provides
    @Singleton
    fun provideMemoryV2Dao(database: OmnixDatabase): MemoryV2Dao = database.memoryV2Dao()

    @Provides
    @Singleton
    fun provideMemory2Access(runtime: Memory2Runtime): Memory2Access = Memory2Access { runtime.memory() }

    @Provides
    @Singleton
    fun provideLocalFactExtractor(models: LocalModelManager): LocalFactExtractorProvider {
        val extractor = LocalLlmFactExtractor(models)
        return LocalFactExtractorProvider { extractor }
    }

    @Provides
    @Singleton
    fun provideEmbeddingSearch(provider: com.omnix.assistant.agent.memory.v2.embed.OnnxEmbeddingSearchProvider): EmbeddingSearchProvider =
        provider
}
