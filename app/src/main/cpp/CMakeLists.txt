cmake_minimum_required(VERSION 3.18.1)

project("comserial")

# Configurar C++ standard
set(CMAKE_CXX_STANDARD 17)

# Adicionar bibliotecas necessárias
find_library(log-lib log)

# Criar biblioteca compartilhada
add_library(comserial SHARED comserial.cpp)

# Linkar bibliotecas
target_link_libraries(comserial ${log-lib})

