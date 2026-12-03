#ifndef MESSAGES_H
#define MESSAGES_H
/* The ways network headers pack their structs: a #pragma pack from an included header (twice), macros of
   attributes from another header, attributes before and after the body, on a typedef, on one field. */
#include "net_compiler.h"
#include "udp.h"

#include "net_pack_begin.h"
typedef struct { char kind; double value; unsigned short port; } NetSample;
typedef struct { short id; NetSample samples[3]; } NetPacket;
#include "net_pack_end.h"

typedef struct { char kind; double value; } NetLoose;           /* after the pop: not packed */

#include "net_pack_begin.h"
typedef struct { char flag; int count; } NetCounter;            /* the second group */
#include "net_pack_end.h"

typedef struct NET_PACKED { char tag; int length; } NetHeader;  /* a macro before the body */
struct NetTrailer { char tag; int crc; } NET_PACKED;            /* ... after it */
typedef struct NetTrailer NetTrailer;
typedef struct { char tag; } NetAligned NET_ALIGN(8);           /* on the typedef: size 1, alignment 8 */
typedef struct { char tag; int value NET_PACKED; } NetField;    /* on one field */
typedef struct NET_PACKED_ALIGN4 { char tag; short value; } NetBoth;   /* a macro of macros */

typedef struct {
    NetHeader header;
    NetPacket packet;
    NetTrailer trailer;
    UDPChannel_Single channel;
} NetFrame;

#ifdef __cplusplus
extern "C" {
#endif
int packetCheck(const NetPacket* packet);
NetPacket makePacket(short id);
int frameCheck(const NetFrame* frame, const NetLoose* loose, const NetCounter* counter, const NetField* field,
               const NetBoth* both);
#ifdef __cplusplus
}
#endif
#endif
