.class public Lio/mesalabs/unica/settings/familyshield/FamilyShieldBootReceiver;
.super Landroid/content/BroadcastReceiver;
.source "FamilyShieldBootReceiver.java"


.method public constructor <init>()V
    .locals 0

    invoke-direct {p0}, Landroid/content/BroadcastReceiver;-><init>()V

    return-void
.end method

.method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V
    .locals 0

    invoke-static {p1}, Lio/mesalabs/unica/settings/familyshield/FamilyShieldGuard;->sync(Landroid/content/Context;)V

    return-void
.end method
