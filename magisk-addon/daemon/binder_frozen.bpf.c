// SPDX-License-Identifier: GPL-2.0
/* tracepoint/binder/binder_transaction —— 只上报 to_proc 命中 frozen_pids 的事务。
 * ctx 字段（已核实 android12-5.10 / android14-6.1 drivers/android/binder_trace.h）：
 *   debug_id(int) target_node(int) to_proc(int=目标 pid) to_thread(int) reply(int) code(u32) flags(u32)
 * 触发点早于 binder_proc_transaction() 的 is_frozen 判定，因此也能看到将被 BR_FROZEN_REPLY 拒绝的同步事务。 */
#include <linux/types.h>
#include <linux/bpf.h>
#include <bpf/bpf_helpers.h>

char LICENSE[] SEC("license") = "GPL";

#define TF_ONE_WAY 0x01

struct event {
    __u32 target_pid;
    __u32 from_pid;
    __u32 code;
    __u8  oneway;
    __u8  reply;
    __u16 pad;
};

struct {
    __uint(type, BPF_MAP_TYPE_RINGBUF);
    __uint(max_entries, 256 * 1024);
} events SEC(".maps");

struct {
    __uint(type, BPF_MAP_TYPE_HASH);
    __type(key, __u32);
    __type(value, __u32);
    __uint(max_entries, 8192);
} frozen_pids SEC(".maps");

/* tracepoint entry（含内核 8 字节 trace_entry 头 + 7 个 4 字节字段，与 binder_trace.h 一致） */
struct txn_ctx {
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
int on_binder_tx(void *ctx)
{
    struct txn_ctx *c = (struct txn_ctx *)ctx;
    __u32 pid = c->to_proc;
    __u32 reply = c->reply, code = c->code, flags = c->flags;
    __u32 *frozen;
    struct event *e;

    if (reply)
        return 0;
    frozen = bpf_map_lookup_elem(&frozen_pids, &pid);
    if (!frozen)
        return 0;                       /* 热路径：一次哈希查找 */
    e = bpf_ringbuf_reserve(&events, sizeof(*e), 0);
    if (!e)
        return 0;
    __builtin_memset(e, 0, sizeof(*e));
    e->target_pid = pid;
    e->code = code;
    e->oneway = !!(flags & TF_ONE_WAY);
    e->from_pid = (__u32)(bpf_get_current_pid_tgid() >> 32);
    bpf_ringbuf_submit(e, 0);
    return 0;
}
