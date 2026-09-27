# COMP535PA

## PA1
### Group 6
Jeanette Hu

Stalbek Ulanbek uulu | TODO

### Implementation Decision:
- The process IP is always 127.0.0.1 in .conf because all routers run on one machine. If we need to ever run routers on different computers, that value would become each machine's real IP.
- Since we need to tell the difference bewteen an attach request and an attach reply, we extended sospfType.
- When we are sending the attach message, we also need to tell the receiver the weight and if the attach is rejected/accepted info. Therefore, we decided to create two new fields, short weight and boolean accepted inside SOSPFPacket.



### Generative AI Tool Used:
claude.ai


### Note for the graders:
- A java short only goes up to 32767, therefore ``` attach 127.0.0.1 50000 ``` would crash terminal() with a NumberFormatException. ``` getShort() ``` won't crash on a number bigger than 32768, but it will silently wrap around to a negative number, which will lead to a failure to bind of our ServerSocket. So please use ports below 32768.
- When a user prompt appears while the user is halfway through typing a command, the line they finish typing becomes the "answer" for the Y/N question. It isn't Y, so it counts as a rejection. This is a consequence of sharing one keyboard between two purposes.

