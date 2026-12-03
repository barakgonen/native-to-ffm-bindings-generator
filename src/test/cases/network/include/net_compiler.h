/* Attribute macros, in a header of their own, as network and embedded code has them. */
#ifndef NET_COMPILER_H
#define NET_COMPILER_H
#define NET_PACKED __attribute__((packed))
#define NET_ALIGN(n) __attribute__((aligned(n)))
#define NET_PACKED_ALIGN4 NET_PACKED NET_ALIGN(4)
#endif
