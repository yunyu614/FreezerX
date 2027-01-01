// SPDX-License-Identifier: GPL-2.0
/*
 * freezerx_binder.bpf.c — FreezerX eBPF Binder transaction monitor
 *
 * Attaches to tracepoint/binder/binder_transaction. Only emits events when the
 * destination pid is present in `frozen_pids`, keeping the hot path to a single
 * hash map lookup.
 */
#include <linux/types.h>
#include <linux/bpf.h>
#include <bpf/bpf_helpers.h>

char LICENSE[] SEC("license") = "GPL";

#define TF_ONE_WAY 0x01

struct binder_wake_event {
    __u32 target_pid;
    __u32 target_uid;
    __u32 from_pid;
    __u32 code;
    __u8  oneway;
    __u8  pad[3];
};

struct {
    __uint(type, BPF_MAP_TYPE_RINGBUF);
    __uint(max_entries, 256 * 1024);
} wake_events SEC(".maps");

struct {
    __uint(type, BPF_MAP_TYPE_HASH);
    __type(key, __u32);
    __type(value, __u32);
    __uint(max_entries, 4096);
} frozen_pids SEC(".maps");

struct {
    __uint(type, BPF_MAP_TYPE_ARRAY);
    __type(key, __u32);
    __type(value, __u64);
    __uint(max_entries, 1);
} ringbuf_drops SEC(".maps");

struct binder_txn_ctx {
    __u16 common_type;
    __u8  common_flags;
    __u8  common_preempt_count;
    __s32 common_pid;
    __u32 debug_id;
    __u32 target_node;
    __u32 to_proc;
    __u32 to_thread;
    __u32 reply;
    __u32 code;
    __u32 flags;
};

SEC("tracepoint/binder/binder_transaction")
int handle_binder_transaction(void *ctx)
{
    struct binder_txn_ctx *c = (struct binder_txn_ctx *)ctx;
    __u32 pid = c->to_proc;
    __u32 *uid_ptr;
    struct binder_wake_event *ev;

    if (c->reply)
        return 0;

    uid_ptr = bpf_map_lookup_elem(&frozen_pids, &pid);
    if (!uid_ptr)
        return 0;

    ev = bpf_ringbuf_reserve(&wake_events, sizeof(*ev), 0);
    if (!ev) {
        __u32 k = 0;
        __u64 *cnt = bpf_map_lookup_elem(&ringbuf_drops, &k);
        if (cnt)
            __sync_fetch_and_add(cnt, 1);
        return 0;
    }

    ev->target_pid = pid;
    ev->target_uid = *uid_ptr;
    ev->from_pid = (__u32)(bpf_get_current_pid_tgid() >> 32);
    ev->code = c->code;
    ev->oneway = (c->flags & TF_ONE_WAY) ? 1 : 0;
    ev->pad[0] = 0;
    ev->pad[1] = 0;
    ev->pad[2] = 0;
    bpf_ringbuf_submit(ev, 0);
    return 0;
}
