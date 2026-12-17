.class public Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuardJobService;
.super Landroid/app/job/JobService;
.source "FamilyShieldGuardJobService.java"


.method public constructor <init>()V
    .locals 0

    invoke-direct {p0}, Landroid/app/job/JobService;-><init>()V

    return-void
.end method

.method public onStartJob(Landroid/app/job/JobParameters;)Z
    .locals 1

    invoke-static {p0}, Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuard;->sync(Landroid/content/Context;)V

    # The work is already done, so there is nothing left running
    const/4 v0, 0x0

    return v0
.end method

.method public onStopJob(Landroid/app/job/JobParameters;)Z
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
