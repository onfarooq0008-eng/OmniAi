# kotlinx.serialization is used through the JsonElement tree API only (no generated serializers).
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# Room entities are accessed by generated code.
-keep class app.omniagent.ai.data.db.** { *; }
