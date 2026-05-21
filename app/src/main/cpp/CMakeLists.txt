cmake_minimum_required(VERSION 3.22.1)

project("qdunitymcp")

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 仅保留 nlohmann/json 单头文件库做 JSON 示例。
# 真实业务（IL2CPP / hook / 内存扫描等）请按需自行接入。
include_directories(
    ${CMAKE_CURRENT_SOURCE_DIR}/includes/json/single_include
)

add_library(${CMAKE_PROJECT_NAME} SHARED
    native-lib.cpp
)

find_library(log-lib log)

target_link_libraries(${CMAKE_PROJECT_NAME}
    ${log-lib}
)

target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE
    -Wno-error=format-security
    -Wno-deprecated-declarations
)
