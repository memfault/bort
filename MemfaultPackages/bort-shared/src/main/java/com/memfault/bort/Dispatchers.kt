package com.memfault.bort

import javax.inject.Qualifier

@Qualifier
annotation class Main

@Qualifier
annotation class IO

@Qualifier
/*
 * You probably want the Cpu, IO or Main dispatcher instead of the Default dispatcher. For CPU-bound work, use the Cpu
 * dispatcher. For blocking I/O, use the IO dispatcher. For short tasks that might hop between several threads, the
 * Main dispatcher should be preferred
 */
annotation class Default

/**
 * Small pool of background priority threads for CPU-bound work such as parsing, scrubbing and compression. Keep
 * blocking I/O (processes, sockets, network) on [IO], it would hold one of the few threads.
 */
@Qualifier
annotation class Cpu
