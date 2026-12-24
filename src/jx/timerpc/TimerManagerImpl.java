package jx.timerpc;

import jx.timer.*;
import jx.zero.*;

import jx.rtc.*;

public class TimerManagerImpl implements TimerManager, Service {
    static final boolean debug = false;
    Naming naming;
    Clock clock;
    IRQ irq;

    // a list of timer-objects; sorted via the expiration entry, next expiration first
    TimerEntry firsttimer;
    TimerEntry helptimer;
    int ticks;

    TimerHandler unblockHandler;

    public TimerManagerImpl() {
	naming =  InitialNaming.getInitialNaming();
	final Object dummy = new Object();
	final CPUManager cpuManager = (CPUManager) naming.lookup("CPUManager");
	clock = (Clock) naming.lookup("Clock");
	irq = (IRQ) naming.lookup("IRQ");

	unblockHandler = new TimerHandler() {
                @Override
		public void timer(Object arg) {
		    cpuManager.unblock((CPUState)arg);
		}
	    };

	final AtomicVariable atomic = cpuManager.getAtomicVariable();
	atomic.set(dummy);
	CPUState cpuState = cpuManager.createCPUState(new ThreadEntry() {
                @Override
		public void run() {
		  cpuManager.setThreadName("TimerManager");
		    for(;;) {
			atomic.blockIfNotEqual(null);
			atomic.set(dummy);
			ticks++;
			helptimer = firsttimer;
			if (debug) Debug.out.println("Timerticks: " + ticks);
	
			// check for timers and do the corresponding calls
			// afterwards, remove the called timer-object

			if (debug) {
			    if (firsttimer != null)
				Debug.out.println("CLOCK: Timer ist eingetragen!");
			}

			// we do a quick hack to get also the timers removed which have a expires already passed
			while (helptimer != null /*&& ticks <= helptimer.get_expires()*/) {
			    if (helptimer.get_expires() /*==*/ <= ticks) {
				// found an expired one. Remove it before the call: meanwhile
				// another thread can put a timer before it.
				irq.disableAll();
				helptimer = firsttimer; // can be a new one that expires earlier
				firsttimer = helptimer.get_next();
				if (firsttimer != null) firsttimer.set_previous(null);
				int ival = helptimer.getInterval();
				if (ival != -1) {
				    // at least one tick, otherwise it is expired for ever
				    helptimer.set_expires(helptimer.get_expires() + Math.max(ival, 1));
				    addTimerEntry(helptimer);
				}
				irq.enableAll();

				// call the method
				if (debug) Debug.out.println("Calling Timer with expires=: " + helptimer.get_expires());
				helptimer.docall();
				helptimer = firsttimer;
			    }
			    else
				break;
			}
		    }
		}
	});
	
	cpuManager.start(cpuState);

	TimerEmulation timerEmulation = (TimerEmulation) naming.lookup("TimerEmulation");
	if (timerEmulation == null) {
	    RTC rtc = new RTCImpl(naming);
	    rtc.installIntervallTimer(atomic, cpuState, RTC.HZ_4);
	    ; // Debug.out.println("TimerManager: Installed RTC timer");
	} else {
	    timerEmulation.installIntervallTimer(atomic, cpuState, 0, 250000);
	    Debug.out.println("TimerManager: Use emulated timer");
	}
    }
    
    @Override
    public Timer addMillisTimer(int expiresFromNowInMillis, TimerHandler handler, Object argument) {
	return addTimer(expiresFromNowInMillis * 1000 / getTimeBaseInMicros(), -1, handler, argument);
    }
    @Override
    public Timer addMillisIntervalTimer(int expiresFromNowInMillis, int intervalInMillis, TimerHandler handler, Object argument) {
	int b = getTimeBaseInMicros();
	return addTimer(expiresFromNowInMillis * 1000 / b, intervalInMillis * 1000 / b, handler, argument);
    }
    @Override
    public Timer addTimer(int expiresFromNow, int interval, TimerHandler handler, Object argument) {
	TimerEntry timer = new TimerEntry(expiresFromNow+ticks, interval, this, handler, argument);
	if (debug) Debug.out.println("Entering addtimer: "+(expiresFromNow+ticks));
	irq.disableAll(); // the thread of the timer manager changes the list too
	addTimerEntry(timer);
	irq.enableAll();
	return timer;
    }
    public Timer addTimerEntry(TimerEntry timer) {
	TimerEntry helper = firsttimer;
	TimerEntry previous = null;

	timer.set_previous(null);
	timer.set_next(null);
	if (firsttimer == null) {
		firsttimer = timer;
	} else {
	    while (helper != null && (helper.get_expires() <= timer.get_expires())) {
		    previous = helper;
		    helper = helper.get_next();
	    }
	    if (previous != null) previous.set_next(timer);
	    else firsttimer = timer;
	    timer.set_next(helper);
	    if (helper != null) helper.set_previous(timer);
	    timer.set_previous(previous);
	}
	if (debug) Debug.out.println("... addtimer finished!");
	return timer;
    }

    /** this method is for cases when we shut down a specific programm and want to delete all
     timers that may be registered but which aren't yet expired
     * @param which
     * @return 
    */
    @Override
    public boolean deleteTimer(TimerHandler which) {

        TimerEntry helper = firsttimer;
        TimerEntry nextone, prevone;
        boolean foundone = false;

	while (helper != null) {
	    if (helper.compare(which)) {
		foundone = true;
		nextone = helper.get_next();
		prevone = helper.get_previous();
		if (prevone == null && helper == firsttimer) {
		    firsttimer = nextone;
		}
		if (prevone != null) {
		    prevone.set_next(nextone);
		}
		if (nextone != null) {
		    nextone.set_previous(prevone);
                    }
		helper = nextone;
	    }
	    else {
		helper = helper.get_next();
	    }
	}
	
	return foundone;
    }    

    /** print all the timer-entrys currently contained in the list */

    public void dumptimers() {
	int amount = 0;
	TimerEntry helper = firsttimer;
	Debug.out.println("DumpTimers at: " + ticks);
	Debug.out.println("\nBegin of timers...\n");
	while (helper != null) {
	    Debug.out.println(helper);
	    Debug.out.println("\n");
	    amount++;
	    helper = helper.get_next();
	}
	
	Debug.out.println("" + amount + " Timers in the TimerList!\n");
	Debug.out.println("...End of timers!");
    }

    @Override
    public int getTimeBaseInMicros() {
	return 250000; // 4 HZ
    }

    @Override
    public int getCurrentTime() {
	return ticks;
    }

    @Override
    public int getCurrentTimePlusMillis(int milliSeconds) {
	return ticks + milliSeconds / 4;
    }


    @Override
    public int getTimeInMillis() {
	return clock.getTimeInMillis();
    }

    @Override
    public void unblockInMillis(CPUState thread, int timeFromNowInMillis) {
	addMillisTimer(timeFromNowInMillis, unblockHandler, thread);
    }

    @Override
    public void unblockInMillisInterval(CPUState thread, int expiresFromNowInMillis, int intervalInMillis) {
	addMillisIntervalTimer(expiresFromNowInMillis, intervalInMillis, unblockHandler, thread);
    }
}
