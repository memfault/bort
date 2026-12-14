# R8 rules for the OTA app. Rules shared by all Bort apps live in ../proguard-common.pro.

# Bundles a android.os.UpdateEngine stub that is implemented
# by the runtime but missing from the SDK.
-libraryjars ../bort-ota-lib/libs/update_engine.jar

# Ignore unused stub subclass.
-dontwarn android.os.UpdateEngine$AllocateSpaceResult
