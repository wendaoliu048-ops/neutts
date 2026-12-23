cmake_minimum_required(VERSION 3.22)
project(neuttsdemo CXX)

find_package(neutts REQUIRED CONFIG)

add_library(speaker SHARED speaker.cpp)
target_link_libraries(speaker neutts::neutts)
