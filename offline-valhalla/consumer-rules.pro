# libradr_valhalla.so binds its JNI entry points by class and method name.
-keepclasseswithmembernames,includedescriptorclasses class com.radr.offline.valhalla.ValhallaJni {
    native <methods>;
}

# The native code creates this exception through its (int, int, byte[]) constructor.
-keep class com.radr.offline.valhalla.ValhallaNativeException {
    <init>(int, int, byte[]);
}
