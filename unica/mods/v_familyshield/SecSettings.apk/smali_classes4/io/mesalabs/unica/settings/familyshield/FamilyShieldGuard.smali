.class public final Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuard;
.super Ljava/lang/Object;
.source "FamilyShieldGuard.java"


.method private constructor <init>()V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

# Puts the Family Shield Private DNS back in place and re-arms the watch on it.
# Does nothing while the master switch is off.
.method public static sync(Landroid/content/Context;)V
    .locals 3

    invoke-virtual {p0}, Landroid/content/Context;->getContentResolver()Landroid/content/ContentResolver;

    move-result-object v0

    const-string v1, "unica_family_shield_enabled"

    const/4 v2, 0x0

    invoke-static {v0, v1, v2}, Landroid/provider/Settings$System;->getInt(Landroid/content/ContentResolver;Ljava/lang/String;I)I

    move-result v1

    const/4 v2, 0x1

    if-ne v1, v2, :cond_return

    invoke-static {v0}, Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuard;->enforceDns(Landroid/content/ContentResolver;)V

    invoke-static {p0}, Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuard;->scheduleWatch(Landroid/content/Context;)V

    :cond_return
    return-void
.end method

# Writes only what differs, so the write does not wake the watch again once the values match.
# The host goes first so the shield is never half applied with the old host and the new mode.
.method private static enforceDns(Landroid/content/ContentResolver;)V
    .locals 3

    const-string v0, "private_dns_specifier"

    const-string v1, "family.cloudflare-dns.com"

    invoke-static {p0, v0}, Landroid/provider/Settings$Global;->getString(Landroid/content/ContentResolver;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    invoke-virtual {v1, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-nez v2, :cond_mode

    invoke-static {p0, v0, v1}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    :cond_mode
    const-string v0, "private_dns_mode"

    const-string v1, "hostname"

    invoke-static {p0, v0}, Landroid/provider/Settings$Global;->getString(Landroid/content/ContentResolver;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    invoke-virtual {v1, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-nez v2, :cond_return

    invoke-static {p0, v0, v1}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    :cond_return
    return-void
.end method

# A content triggered job fires once per change and is then gone, so it is scheduled again
# every time it runs. It cannot be persisted, which is why the boot receiver schedules it too.
.method private static scheduleWatch(Landroid/content/Context;)V
    .locals 8

    const-string v0, "jobscheduler"

    invoke-virtual {p0, v0}, Landroid/content/Context;->getSystemService(Ljava/lang/String;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Landroid/app/job/JobScheduler;

    if-eqz v0, :cond_return

    new-instance v1, Landroid/content/ComponentName;

    const-class v2, Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuardJobService;

    invoke-direct {v1, p0, v2}, Landroid/content/ComponentName;-><init>(Landroid/content/Context;Ljava/lang/Class;)V

    new-instance v2, Landroid/app/job/JobInfo$Builder;

    const v3, 0x46534744

    invoke-direct {v2, v3, v1}, Landroid/app/job/JobInfo$Builder;-><init>(ILandroid/content/ComponentName;)V

    const/4 v4, 0x0

    const-string v1, "private_dns_mode"

    invoke-static {v1}, Landroid/provider/Settings$Global;->getUriFor(Ljava/lang/String;)Landroid/net/Uri;

    move-result-object v1

    new-instance v3, Landroid/app/job/JobInfo$TriggerContentUri;

    invoke-direct {v3, v1, v4}, Landroid/app/job/JobInfo$TriggerContentUri;-><init>(Landroid/net/Uri;I)V

    invoke-virtual {v2, v3}, Landroid/app/job/JobInfo$Builder;->addTriggerContentUri(Landroid/app/job/JobInfo$TriggerContentUri;)Landroid/app/job/JobInfo$Builder;

    const-string v1, "private_dns_specifier"

    invoke-static {v1}, Landroid/provider/Settings$Global;->getUriFor(Ljava/lang/String;)Landroid/net/Uri;

    move-result-object v1

    new-instance v3, Landroid/app/job/JobInfo$TriggerContentUri;

    invoke-direct {v3, v1, v4}, Landroid/app/job/JobInfo$TriggerContentUri;-><init>(Landroid/net/Uri;I)V

    invoke-virtual {v2, v3}, Landroid/app/job/JobInfo$Builder;->addTriggerContentUri(Landroid/app/job/JobInfo$TriggerContentUri;)Landroid/app/job/JobInfo$Builder;

    # React within a second of the change (the system minimums are 500 ms and 1000 ms)
    const-wide/16 v5, 0x1f4

    invoke-virtual {v2, v5, v6}, Landroid/app/job/JobInfo$Builder;->setTriggerContentUpdateDelay(J)Landroid/app/job/JobInfo$Builder;

    const-wide/16 v5, 0x3e8

    invoke-virtual {v2, v5, v6}, Landroid/app/job/JobInfo$Builder;->setTriggerContentMaxDelay(J)Landroid/app/job/JobInfo$Builder;

    invoke-virtual {v2}, Landroid/app/job/JobInfo$Builder;->build()Landroid/app/job/JobInfo;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/app/job/JobScheduler;->schedule(Landroid/app/job/JobInfo;)I

    :cond_return
    return-void
.end method
