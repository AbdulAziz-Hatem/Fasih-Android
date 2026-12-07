cmake_minimum_required(VERSION 3.16)
project(fasih_adapt LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(fasih_adapt STATIC
    fasih_hts_voice.cpp
    fasih_features.cpp
    fasih_align.cpp
    fasih_adapt.cpp
)
target_include_directories(fasih_adapt PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(fasih_adapt PRIVATE -Wall -Wextra)

enable_testing()
add_executable(test_fasih_adapt tests/test_fasih_adapt.cpp)
target_link_libraries(test_fasih_adapt PRIVATE fasih_adapt)
add_test(NAME test_fasih_adapt COMMAND test_fasih_adapt ${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/assets/data/voices/Arabic/Zayd)
