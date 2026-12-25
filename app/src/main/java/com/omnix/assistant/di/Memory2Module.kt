package com.omnix.assistant.di

import android.content.Context
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.memory.copy.CopyNotes
import com.omnix.assistant.agent.memory.copy.GoogleAccess
import com.omnix.assistant.agent.memory.copy.GoogleFolder
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.OmnixCopySource
import com.omnix.assistant.agent.memory.copy.PhoneCopyNotes
import com.omnix.assistant.agent.memory.copy.PhoneCopyPlace
import com.omnix.assistant.agent.memory.copy.PlayGoogleAccess
import com.omnix.assistant.agent.memory.manager.Memory2Access
import com.omnix.assistant.agent.memory.manager.OmnixTalkMemory
import com.omnix.assistant.agent.memory.manager.TalkMemory
import com.omnix.assistant.agent.memory.v2.embed.SaidVectors
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.MemoryRequests
import com.omnix.assistant.agent.memory.v2.recall.SaidMemory
import com.omnix.assistant.agent.memory.v2.store.CloudRequestInterpreter
import com.omnix.assistant.agent.memory.v2.store.EmbeddingSearchProvider
import com.omnix.assistant.agent.memory.v2.store.EncryptedHiddenStorage
import com.omnix.assistant.agent.memory.v2.store.LocalFactExtractorProvider
import com.omnix.assistant.agent.memory.v2.store.LocalLlmFactExtractor
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.agent.memory.v2.store.MemoryV2Dao
import com.omnix.assistant.agent.memory.v2.store.RoomSaidLog
import com.omnix.assistant.data.local.OmnixDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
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

    @Provides
    @Singleton
    fun provideHiddenMemory(storage: EncryptedHiddenStorage): HiddenMemory = HiddenMemory(storage)

    @Provides
    @Singleton
    fun provideSaidMemory(log: RoomSaidLog, hidden: HiddenMemory, vectors: SaidVectors): SaidMemory = SaidMemory(log, hidden, vectors)

    @Provides
    @Singleton
    fun provideMemoryRequests(
        said: SaidMemory,
        hidden: HiddenMemory,
        interpreter: CloudRequestInterpreter,
        runtime: Memory2Runtime
    ): MemoryRequests = MemoryRequests(said, hidden, interpreter) { runtime.factsAsTurns() }

    @Provides
    @Singleton
    fun provideTalkMemory(talks: OmnixTalkMemory): TalkMemory = talks

    @Provides
    @Singleton
    fun provideCopyNotes(notes: PhoneCopyNotes): CopyNotes = notes

    @Provides
    @Singleton
    fun provideMemoryCopies(
        source: OmnixCopySource,
        notes: CopyNotes,
        phone: PhoneCopyPlace,
        google: PlayGoogleAccess,
        @ApplicationContext context: Context
    ): MemoryCopies = MemoryCopies(source, notes, phone, { GoogleFolder(it, notes.phoneId, google) }, { context.cacheDir })

    @Provides
    fun provideGoogleAccess(google: PlayGoogleAccess): GoogleAccess = google
}
