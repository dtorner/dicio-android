package org.stypox.dicio.skills.telephone

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

object SkillSettingsTelephoneSerializer : Serializer<SkillSettingsTelephone> {
    override val defaultValue: SkillSettingsTelephone = SkillSettingsTelephone.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): SkillSettingsTelephone {
        try {
            return SkillSettingsTelephone.parseFrom(input)
        } catch (exception: InvalidProtocolBufferException) {
            throw CorruptionException("Cannot read proto", exception)
        }
    }

    override suspend fun writeTo(t: SkillSettingsTelephone, output: OutputStream) {
        t.writeTo(output)
    }
}
