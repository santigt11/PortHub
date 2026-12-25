// The "Fps" button in Hades' Options > Display, as x64 code for the unused end of .text in
// EngineWin64sv.dll (Steam build 38290). It runs inside the game, through Box64.
// probe.c copies it to 0x4d3660 and points two places in the engine at it:
//   0x1cda75, after the VSync button is made, calls fps_menu;
//   0x1ce782, at the end of the function that draws the toggles, jumps to refresh_all.
// fps_menu_blob.h holds the assembled bytes. After a change here, run fps_menu.py.
// The names of the engine's functions are ours, from what they do.

.intel_syntax noprefix
.text
.set engine, fps_menu - 0x4d3660
.set new_button, engine + 0x154410          // (memory, screen)
.set set_owner, engine + 0x157500           // (button, the screen's component list)
.set push_back, engine + 0x539a0            // (vector, &button)
.set name_button, engine + 0x18dbd0         // (map, layout name, button)
.set set_action, engine + 0x55cc0           // (action slot, action)
.set manage_action, engine + 0x1ceb40       // copies and frees the action
.set find_name, engine + 0x1f38d0           // (text), gives an id
.set find_graphic, engine + 0x179460        // (&out, id)
.set set_graphic, engine + 0x154970         // (button, graphic)
.set aligned_malloc, engine + 0x4d5248      // import slot of _aligned_malloc

// r14 is the Display screen being built. Other registers and the flags must survive.
.globl fps_menu
fps_menu:
    push rbx
    pushfq
    sub rsp, 0x48
    mov ecx, 0xa88                          // size of a button
    mov edx, 8
    call qword ptr [rip + aligned_malloc]
    mov rcx, rax
    mov rdx, r14
    call new_button
    mov rbx, rax
    mov qword ptr [rip + button], rbx
    mov rcx, rbx
    lea rdx, [r14 + 0x60]
    call set_owner
    mov qword ptr [rsp + 0x20], rbx
    lea rdx, [rsp + 0x20]
    lea rcx, [r14 + 0x148]
    call push_back
    lea rcx, [r14 + 0x1b8]
    lea rdx, [rip + layout_name]            // FPSButton in ResolutionScreen.sjson
    mov r8, rbx
    call name_button
    mov qword ptr [rsp + 0x20], r14
    lea rax, [rip + manage_action]
    mov qword ptr [rsp + 0x30], rax
    lea rax, [rip + pressed]
    mov qword ptr [rsp + 0x38], rax
    lea rcx, [rbx + 0x920]
    lea rdx, [rsp + 0x20]
    call set_action
    add rsp, 0x48
    popfq
    pop rbx
    mov edx, 0x10                           // the instruction the hook replaced
    ret

refresh_all:
    call refresh
    mov rbx, qword ptr [rsp + 0x30]         // the end of the engine's own function
    add rsp, 0x20
    pop rdi
    ret

pressed:                                    // next choice, back to Auto after the last
    sub rsp, 0x28
    mov eax, dword ptr [rip + choice]
    inc eax
    cmp eax, 6
    jb 1f
    xor eax, eax
1:  mov dword ptr [rip + choice], eax
    call refresh
    add rsp, 0x28
    ret

refresh:                                    // label, and the on or off picture
    push rbx
    sub rsp, 0x30
    mov rbx, qword ptr [rip + button]
    test rbx, rbx
    je 3f
    mov eax, dword ptr [rip + choice]
    lea ecx, [rax + rax * 4]                // ten bytes to a label
    shl ecx, 1
    lea rdx, [rip + labels]
    add rdx, rcx
    mov rcx, rbx
    mov rax, qword ptr [rbx]
    call qword ptr [rax + 0x138]            // set the button's text
    lea rcx, [rbx + 0x1f0]                  // name of the off picture
    cmp dword ptr [rip + choice], 0
    je 1f
    lea rcx, [rbx + 0x1c0]                  // name of the on picture
1:  test byte ptr [rcx + 0x17], 0x80        // long strings are held by pointer
    je 2f
    mov rcx, qword ptr [rcx]
2:  call find_name
    mov edx, eax
    lea rcx, [rsp + 0x20]
    call find_graphic
    mov edx, dword ptr [rax]
    mov rcx, rbx
    call set_graphic
3:  add rsp, 0x30
    pop rbx
    ret

.balign 4, 0x90
choice:                                     // 0 to 5; probe.c sets it and dispatch.c reads it
    .long 0
    .long 0
button:
    .quad 0
layout_name:
    .asciz "mFPSButton"
labels:                                     // same order as fps_limits in probe.c
    .ascii "Fps: Auto\0"
    .ascii "Fps: 30\0\0\0"
    .ascii "Fps: 60\0\0\0"
    .ascii "Fps: 90\0\0\0"
    .ascii "Fps: 120\0\0"
    .ascii "Fps: 144\0\0"
