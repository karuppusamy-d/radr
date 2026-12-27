# Injected with CMAKE_PROJECT_INCLUDE: the Android protobuf build has no runnable protoc, so code generation uses the host one.
if(RIDEHUD_HOST_PROTOC AND NOT TARGET protobuf::protoc)
  add_executable(protobuf::protoc IMPORTED GLOBAL)
  set_target_properties(protobuf::protoc PROPERTIES IMPORTED_LOCATION "${RIDEHUD_HOST_PROTOC}")
  set(Protobuf_PROTOC_EXECUTABLE "${RIDEHUD_HOST_PROTOC}" CACHE FILEPATH "Host protoc" FORCE)
endif()
