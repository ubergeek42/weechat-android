cmake_minimum_required(VERSION 3.22.1)

project("native-lib")

add_library(native-lib SHARED network_blocked_reason.c)
find_library(android-lib android REQUIRED)
target_link_libraries(native-lib ${android-lib})
